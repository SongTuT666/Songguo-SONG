package com.songguomusic.app.player

import android.os.SystemClock
import android.util.Log
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.prefs.AudioTransitionMode
import com.songguomusic.app.data.prefs.DEFAULT_CROSSFADE_DURATION_SECONDS
import com.songguomusic.app.data.prefs.MAX_CROSSFADE_DURATION_SECONDS
import com.songguomusic.app.data.prefs.MIN_CROSSFADE_DURATION_SECONDS
import com.songguomusic.app.player.fusion.OverlapHeadroom
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val CROSSFADE_LOG_TAG = "SongguoCrossfade"

// Smooth, musical fade envelopes gated together under the Crossfade setting.
// Pause keeps the 450 ms perceptual power-curve taper to 0; Play/Resume uses a brisk 180 ms
// swell from a non-zero audible floor (0.36) so pressing Play responds immediately without pop.
internal const val AUDIO_FADE_PAUSE_MS = 450L
internal const val AUDIO_FADE_RESUME_MS = 180L
internal const val AUDIO_FADE_RESUME_START_GAIN = 0.36f
internal const val AUDIO_FADE_CROSSFADE_PAUSE_MS = 380L
internal const val AUDIO_FADE_CROSSFADE_RESUME_MS = 180L
internal const val AUDIO_FADE_MANUAL_CROSSFADE_MIN_MS = 1_200L
internal const val AUDIO_FADE_MANUAL_CROSSFADE_MAX_MS = 2_200L
internal const val AUDIO_FADE_MANUAL_SWITCH_OUT_MS = 240L
internal const val AUDIO_FADE_MANUAL_SWITCH_IN_MS = 380L
internal const val AUDIO_FADE_SEEK_IN_MS = 60L
internal const val AUDIO_FADE_FALLBACK_OUTRO_MS = 1_200L
internal const val AUDIO_FADE_FALLBACK_INTRO_MS = 500L
internal const val AUDIO_FADE_MIN_TRACK_MS = 10_000L
internal const val AUDIO_FADE_STEP_MS = 16L
internal const val AUDIO_FADE_OUTRO_TICK_MS = 32L
internal const val CROSSFADE_PREWARM_LEAD_MS = 3_500L
internal const val CROSSFADE_ONLINE_PREFETCH_LEAD_MS = 6_500L

/** Equal-power fade-in curve (constant total loudness when two tracks overlap). */
internal fun equalPowerFadeInGain(progress: Float): Float {
    val t = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 1f
    return sin(t.toDouble() * (PI / 2.0)).toFloat().coerceIn(0f, 1f)
}

/** Equal-power fade-out curve (constant total loudness when two tracks overlap). */
internal fun equalPowerFadeOutGain(progress: Float): Float {
    val t = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 1f
    return cos(t.toDouble() * (PI / 2.0)).toFloat().coerceIn(0f, 1f)
}

/**
 * Smooth mid-overlap anti-clip headroom envelope (`-2.16 dB` at `progress = 0.5`, exact `1.0f`
 * on the outer 10% tails where the quieter track is already `<= -16 dB`).
 * Protects loud 0 dBFS mastered tracks from `+3.0 dB` equal-power sum clipping in AudioFlinger
 * when per-track Fusion [OverlapHeadroom] is not active, without dipping late-overlap resume gain.
 */
internal fun crossfadeAntiClipHeadroom(progress: Float): Float {
    val t = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    if (t <= 0.10f || t >= 0.90f) return 1f
    val s = sin(((t - 0.10) / 0.80) * PI)
    return (1.0 - 0.22 * s * s).toFloat().coerceIn(0.75f, 1f)
}

/**
 * Perceptual fade-in curve for track introductions starting from silence (`t^2.2`):
 * avoids a sudden initial loudness jump from 0 on linear AudioTrack gain.
 */
internal fun perceptualFadeInGain(progress: Float): Float {
    val t = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 1f
    return t.toDouble().pow(2.2).toFloat().coerceIn(0f, 1f)
}

/** Smooth ease-out interpolation factor (`1 - (1 - t)^1.6`) for snappy play/resume swell. */
internal fun resumeSwellFactor(progress: Float): Float {
    val t = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 1f
    return (1.0 - (1.0 - t.toDouble()).pow(1.6)).toFloat().coerceIn(0f, 1f)
}

/**
 * Play/Resume envelope starting from a non-zero audible floor ([AUDIO_FADE_RESUME_START_GAIN])
 * and blooming smoothly to `1.0` so pressing Play feels instant rather than delayed.
 */
internal fun playResumeFadeInGain(
    progress: Float,
    startGain: Float = AUDIO_FADE_RESUME_START_GAIN,
): Float {
    val floor = startGain.coerceIn(0f, 1f)
    return (floor + (1f - floor) * resumeSwellFactor(progress)).coerceIn(0f, 1f)
}

/**
 * Perceptual fade-out curve for single-track Pause (`(1 - t)^2.2`):
 * smoothly tapers loudness into silence instead of dropping off a cliff in the final 30 ms.
 */
internal fun perceptualFadeOutGain(progress: Float): Float {
    val t = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 1f
    return (1.0 - t.toDouble()).pow(2.2).toFloat().coerceIn(0f, 1f)
}

/** Manual track-switch crossfade duration derived from the user's crossfade window. */
internal fun manualCrossfadeWindowMs(requestedSeconds: Int): Long =
    (requestedSeconds * 1_000L).coerceIn(AUDIO_FADE_MANUAL_CROSSFADE_MIN_MS, AUDIO_FADE_MANUAL_CROSSFADE_MAX_MS)

/**
 * Effective crossfade overlap window in milliseconds for a track of length [durationMs],
 * honoring the user's [requestedSeconds] (1..12s, Apple Music range) while never exceeding
 * one-third of a shorter track.
 */
internal fun effectiveCrossfadeWindowMs(
    durationMs: Long,
    requestedSeconds: Int = DEFAULT_CROSSFADE_DURATION_SECONDS,
): Long {
    if (durationMs < AUDIO_FADE_MIN_TRACK_MS) return 0L
    val requestedMs = requestedSeconds.coerceIn(MIN_CROSSFADE_DURATION_SECONDS, MAX_CROSSFADE_DURATION_SECONDS) * 1_000L
    val maxWindowMs = (durationMs / 3L).coerceAtLeast(0L)
    val clamped = minOf(requestedMs, maxWindowMs)
    return if (clamped >= 1_000L) clamped else 0L
}

/**
 * Apple Music album continuity rule: sequential consecutive tracks belonging to the same album
 * stay natively gapless (no crossfade), while shuffled tracks still crossfade.
 */
internal fun isSameAlbumConsecutiveTracks(
    current: Song,
    next: Song,
    playMode: PlayMode,
    currentIndex: Int,
    nextIndex: Int,
): Boolean {
    if (playMode != PlayMode.LIST_LOOP) return false
    if (nextIndex != currentIndex + 1) return false
    if (current.source != next.source) return false
    val currentAlbum = current.album.trim()
    val nextAlbum = next.album.trim()
    if (currentAlbum.isEmpty() || !currentAlbum.equals(nextAlbum, ignoreCase = true)) return false
    val currentAlbumId = current.platformData["album_id"]?.trim().orEmpty()
    val nextAlbumId = next.platformData["album_id"]?.trim().orEmpty()
    if (currentAlbumId.isNotEmpty() && nextAlbumId.isNotEmpty()) {
        return currentAlbumId == nextAlbumId
    }
    if (current.isLocal && current.albumId > 0L && next.albumId > 0L) {
        return current.albumId == next.albumId
    }
    val currentArtist = current.artist.trim()
    val nextArtist = next.artist.trim()
    return currentArtist.isEmpty() || nextArtist.isEmpty() ||
        currentArtist.equals(nextArtist, ignoreCase = true)
}

/** Pure policy deciding whether an automatic track-to-track transition should overlap crossfade. */
internal fun shouldCrossfadeTracks(
    mode: AudioTransitionMode,
    current: Song?,
    next: Song?,
    playMode: PlayMode,
    currentIndex: Int,
    nextIndex: Int,
    durationMs: Long,
    requestedSeconds: Int,
    sleepWaitingForTrackEnd: Boolean,
    playlistKey: String? = null,
): Boolean {
    if (mode == AudioTransitionMode.OFF) return false
    if (sleepWaitingForTrackEnd || playMode == PlayMode.REPEAT_ONE) return false
    if (current == null || next == null || currentIndex == nextIndex) return false
    if (effectiveCrossfadeWindowMs(durationMs, requestedSeconds) <= 0L) return false
    // Being neighbours in a user playlist does not mean these are consecutive
    // album tracks. Keep album playback and ordinary crossfade gapless as before.
    val smartPlaylist = mode == AudioTransitionMode.SMART &&
        playlistKey != null && MusicSource.entries.any {
                it != MusicSource.SPOTIFY && playlistKey.startsWith("${it.name}:")
            }
    if (!smartPlaylist && isSameAlbumConsecutiveTracks(current, next, playMode, currentIndex, nextIndex)) return false
    return true
}

/** Fallback outro attenuation when dual-deck overlap could not pre-arm in time. */
internal fun trackOutroFadeGain(
    positionMs: Long,
    durationMs: Long,
    fadeOutWindowMs: Long = AUDIO_FADE_FALLBACK_OUTRO_MS,
    minTrackDurationMs: Long = AUDIO_FADE_MIN_TRACK_MS,
): Float {
    if (durationMs < minTrackDurationMs || positionMs < 0L || fadeOutWindowMs <= 0L) return 1f
    val remainingMs = (durationMs - positionMs).coerceAtLeast(0L)
    if (remainingMs >= fadeOutWindowMs) return 1f
    val progress = 1f - remainingMs.toFloat() / fadeOutWindowMs.toFloat()
    return equalPowerFadeOutGain(progress)
}

/** Per-deck bundle returned when creating an ExoPlayer playback deck. */
@UnstableApi
internal data class PlaybackDeckBundle(
    val player: ExoPlayer,
    val renderer: PreferredAudioRenderer,
)

/**
 * Media3 dual-deck A/B Crossfade and smooth pause/resume envelope controller:
 * - Zero-splice A/B transition: pre-arms the **incoming** track on a second Media3 deck
 *   (`volume = 0f`, paused). When the overlap window begins, the **outgoing** track continues
 *   playing untouched on its existing AudioTrack while fading `1.0 -> 0.0`, while the pre-armed
 *   incoming deck is promoted to primary and fades `0.0 -> 1.0`. Once the outgoing track finishes
 *   fading out, it is immediately stopped and released (0 idle cost).
 * - Smooth pause/resume fade: both single-deck playback and mid-overlap blends gently fade out
 *   before pausing and gently swell in on play/resume whenever Crossfade is enabled.
 */
@UnstableApi
internal class PlaybackAudioFadeController(
    private val scope: CoroutineScope,
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val logOverlapStart: (String) -> Unit = { Log.i(CROSSFADE_LOG_TAG, it) },
    private val onOverlapStateChanged: () -> Unit = {},
) {
    private class PreArmedIncomingDeck(
        val key: String,
        val player: ExoPlayer,
        val renderer: PreferredAudioRenderer,
        var ready: Boolean = false,
        var listener: Player.Listener? = null,
    )

    @Volatile
    var transitionMode: AudioTransitionMode = AudioTransitionMode.CROSSFADE
        private set

    @Volatile
    var crossfadeDurationSeconds: Int = DEFAULT_CROSSFADE_DURATION_SECONDS
        private set

    val enabled: Boolean
        get() = transitionMode != AudioTransitionMode.OFF

    private var rampJob: Job? = null
    private var generation = 0L
    private class PendingFadeIn(
        val player: Player,
        val durationMs: Long,
        val startGain: Float,
        val useResumeCurve: Boolean,
        val armedAtMs: Long,
    )
    private var pendingFadeIn: PendingFadeIn? = null
    private var outroAttenuated = false
    private var externalVolumeScale = 1f
    private var lastPrimaryLogicalGain = 1f
    private var lastOutgoingLogicalGain = 1f

    private fun writePrimaryVolume(player: Player?, logicalGain: Float) {
        val clamped = logicalGain.coerceIn(0f, 1f)
        lastPrimaryLogicalGain = clamped
        player?.volume = (clamped * externalVolumeScale).coerceIn(0f, 1f)
    }

    private fun writeOutgoingVolume(player: Player?, logicalGain: Float) {
        val clamped = logicalGain.coerceIn(0f, 1f)
        lastOutgoingLogicalGain = clamped
        player?.volume = (clamped * externalVolumeScale).coerceIn(0f, 1f)
    }

    /** Applies external AudioFocus ducking cleanly to both active and outgoing decks. */
    fun setExternalVolumeScale(scale: Float, primaryPlayer: Player?) {
        val clamped = scale.coerceIn(0.05f, 1f)
        if (abs(externalVolumeScale - clamped) < 0.001f) return
        externalVolumeScale = clamped
        if (primaryPlayer != null) {
            val logical = if (isRampActive || isOverlapCrossfadeActive || isFadingOutToPause || pendingFadeIn != null || outroAttenuated) {
                lastPrimaryLogicalGain
            } else {
                1f.also { lastPrimaryLogicalGain = it }
            }
            runCatching { primaryPlayer.volume = (logical * clamped).coerceIn(0f, 1f) }
        }
        outgoingPlayer?.let { outDeck ->
            runCatching { outDeck.volume = (lastOutgoingLogicalGain * clamped).coerceIn(0f, 1f) }
        }
    }

    /** True only when a single-deck auto-transition genuinely faded out track A (never during pause fade-out or focus ducking). */
    fun shouldArmAutoTransitionFallbackFadeIn(player: Player): Boolean {
        if (!enabled || isOverlapCrossfadeActive || isFadingOutToPause) return false
        if (outroAttenuated) return true
        val scale = externalVolumeScale.coerceAtLeast(0.05f)
        return (player.volume / scale).coerceIn(0f, 1f) < 0.95f
    }

    /** Watchdog called by the position ticker: heals any stuck low volume when no fade owns it. */
    fun ensureAudibleWhenPlaying(player: Player) {
        val pending = pendingFadeIn
        if (pending != null && pending.player === player && player.isPlaying &&
            player.volume <= 0.02f && nowMs() - pending.armedAtMs >= 1_500L
        ) {
            pendingFadeIn = null
            outroAttenuated = false
            writePrimaryVolume(player, 1f)
            return
        }
        if (isRampActive || isOverlapCrossfadeActive || isFadingOutToPause || pendingFadeIn != null || outroAttenuated) {
            return
        }
        val expected = externalVolumeScale.coerceIn(0.05f, 1f)
        if (player.volume < expected - 0.02f) {
            writePrimaryVolume(player, 1f)
        }
    }

    // Pre-armed next-track deck (only allocated during the ~3.5s pre-arm lead before overlap).
    private var preArmed: PreArmedIncomingDeck? = null
    private var preArmFailedKey: String? = null

    // Active dual-deck overlap state:
    private var outgoingPlayer: ExoPlayer? = null
    private var outgoingListener: Player.Listener? = null
    private var crossfadeJob: Job? = null
    private var crossfadeDurationMs = 0L
    private var crossfadeProgress = 0f
    private var adaptiveOverlap = false
    private var overlapGain: OverlapHeadroom? = null
    // A measured dual-deck window is separate from manual next and ordinary crossfade.
    internal fun visualOverlap(): VisualHandoff? {
        val outgoing = outgoingPlayer ?: return null
        val incoming = crossfadePrimary ?: return null
        val from = outgoing.currentMediaItem?.mediaId ?: return null
        val to = incoming.currentMediaItem?.mediaId ?: return null
        // A late incoming start has its own gain and media clock. Neither a focus
        // duck nor a user pause should pick a different lyric line.
        return VisualHandoff(from, to, crossfadeDurationMs, splitMs = 0L,
            progress = crossfadeProgress.coerceIn(0f, 1f),
            fromPositionMs = outgoing.currentPosition.coerceAtLeast(0L),
            toPositionMs = incoming.currentPosition.coerceAtLeast(0L),
            fromWeight = lastOutgoingLogicalGain,
            toWeight = if (crossfadeProgress > 0f) lastPrimaryLogicalGain else 0f)
    }

    val adaptiveProgress: Float?
        get() = if (adaptiveOverlap && transitionMode == AudioTransitionMode.SMART &&
            outgoingPlayer != null && crossfadeProgress > 0f &&
            (crossfadePaused || isFadingOutToPause ||
                (crossfadePrimary?.isPlaying == true && outgoingPlayer?.isPlaying == true))
        ) crossfadeProgress else null
    private var crossfadePaused = false
    private var crossfadePrimary: Player? = null
    private var crossfadeOnFinished: (() -> Unit)? = null

    var isFadingOutToPause: Boolean = false
        private set

    val isRampActive: Boolean
        get() = rampJob?.isActive == true

    val isCrossfadePaused: Boolean
        get() = crossfadePaused

    val isOverlapCrossfadeActive: Boolean
        get() = crossfadeJob?.isActive == true || crossfadePaused || outgoingPlayer != null

    /** True while a dual-deck crossfade is actively running (keeps FGS alive). */
    val isActiveOverlapForForeground: Boolean
        get() = isOverlapCrossfadeActive && !crossfadePaused && !isFadingOutToPause

    /** A paused overlap still owns its decks, but no longer has a loop to lift a new item from zero. */
    fun canContinueManualOverlap(player: Player?): Boolean =
        player != null && crossfadePrimary === player && !crossfadePaused && !isFadingOutToPause &&
            crossfadeJob?.isActive == true

    /** Each new timeline must have exactly one owner for the incoming gain. */
    fun armTimelineFadeIn(
        player: Player,
        durationMs: Long,
        continueManualOverlap: Boolean = false,
        resume: Boolean = false,
    ) {
        if (continueManualOverlap && canContinueManualOverlap(player)) {
            player.volume = 0f
            return
        }
        cancelAll(player, restoreVolume = false)
        if (resume) armResumeFadeIn(player, durationMs) else armFadeIn(player, durationMs)
    }

    fun setTransitionMode(newMode: AudioTransitionMode, activePlayer: Player?) {
        if (transitionMode == newMode) return
        transitionMode = newMode
        if (newMode == AudioTransitionMode.OFF) {
            cancelAll(activePlayer, restoreVolume = true)
        } else {
            releasePreArmedIncoming()
        }
    }

    fun setCrossfadeDurationSeconds(seconds: Int) {
        val clamped = seconds.coerceIn(MIN_CROSSFADE_DURATION_SECONDS, MAX_CROSSFADE_DURATION_SECONDS)
        if (crossfadeDurationSeconds == clamped) return
        crossfadeDurationSeconds = clamped
        if (!isOverlapCrossfadeActive) {
            releasePreArmedIncoming()
        }
    }

    fun hasFailedPrepareFor(key: String): Boolean = preArmFailedKey == key

    fun isIncomingPreparedFor(key: String): Boolean = preArmed?.key == key

    fun isIncomingReadyFor(key: String): Boolean {
        val deck = preArmed ?: return false
        return deck.key == key && deck.ready && deck.player.playbackState == Player.STATE_READY
    }

    /** Pre-arms the incoming next track on a second deck so overlap starts with 0 splice. */
    fun prepareIncomingDeck(
        key: String,
        prepareDeck: (ExoPlayer) -> Unit,
        buildIncomingDeck: () -> PlaybackDeckBundle,
    ) {
        if (!enabled || isOverlapCrossfadeActive) return
        if (preArmed?.key == key || preArmFailedKey == key) return
        releasePreArmedIncoming()
        val bundle = try {
            buildIncomingDeck()
        } catch (e: Exception) {
            Log.w(CROSSFADE_LOG_TAG, "Unable to create incoming crossfade deck: ${e.message}")
            preArmFailedKey = key
            return
        }
        val deck = bundle.player
        val holder = PreArmedIncomingDeck(
            key = key,
            player = deck,
            renderer = bundle.renderer,
        )
        preArmed = holder
        deck.volume = 0f
        deck.playWhenReady = false
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (preArmed !== holder) return
                if (playbackState == Player.STATE_READY) {
                    holder.ready = true
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (preArmed !== holder) return
                Log.w(CROSSFADE_LOG_TAG, "Incoming deck prepare error (${error.errorCodeName})")
                preArmFailedKey = key
                releasePreArmedIncoming()
            }
        }
        holder.listener = listener
        deck.addListener(listener)
        try {
            prepareDeck(deck)
            deck.prepare()
        } catch (e: Exception) {
            Log.w(CROSSFADE_LOG_TAG, "Incoming deck setup failed: ${e.message}")
            preArmFailedKey = key
            releasePreArmedIncoming()
        }
    }

    /** Zero-splice A/B equal-power overlap crossfade. */
    fun beginOverlapCrossfade(
        key: String,
        outgoing: ExoPlayer,
        overlapMs: Long,
        adaptive: Boolean,
        headroom: OverlapHeadroom? = null,
        promoteIncoming: (ExoPlayer, PreferredAudioRenderer) -> Boolean,
        onOverlapFinished: () -> Unit = {},
    ): Boolean {
        val holder = preArmed ?: return false
        if (!enabled || overlapMs < 500L || holder.key != key || !isIncomingReadyFor(key)) return false

        holder.listener?.let { runCatching { holder.player.removeListener(it) } }
        holder.listener = null
        preArmed = null
        preArmFailedKey = null

        val incoming = holder.player
        val incomingRenderer = holder.renderer

        generation++
        rampJob?.cancel()
        rampJob = null
        pendingFadeIn = null
        isFadingOutToPause = false
        outroAttenuated = false

        val rawOutVol = (outgoing.volume / externalVolumeScale.coerceAtLeast(0.05f)).coerceIn(0f, 1f)
        val startOutVol = rawOutVol.takeIf { it > 0.05f } ?: 1f
        incoming.volume = 0f

        outgoingPlayer = outgoing
        crossfadePrimary = incoming
        crossfadeDurationMs = overlapMs
        crossfadeProgress = 0f
        crossfadePaused = false
        crossfadeOnFinished = onOverlapFinished
        onOverlapStateChanged()

        val promoted = try {
            promoteIncoming(incoming, incomingRenderer)
        } catch (e: Exception) {
            Log.w(CROSSFADE_LOG_TAG, "Crossfade deck promote failed: ${e.message}")
            false
        }
        if (!promoted) {
            outgoingPlayer = null
            crossfadePrimary = null
            crossfadeOnFinished = null
            onOverlapStateChanged()
            runCatching {
                incoming.stop()
                incoming.release()
            }
            return false
        }

        val endWatcher = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (outgoingPlayer !== outgoing) return
                if (playbackState == Player.STATE_ENDED) {
                    releaseOutgoingDeckOnly()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (outgoingPlayer !== outgoing) return
                releaseOutgoingDeckOnly()
            }
        }
        outgoingListener = endWatcher
        outgoing.addListener(endWatcher)

        val token = ++generation
        // Never print raw signed URLs embedded in crossfade keys.
        val safeKeyKind = key.substringBefore(':')
        logOverlapStart("event=ab_crossfade_start overlapMs=$overlapMs kind=$safeKeyKind")
        adaptiveOverlap = adaptive
        overlapGain = if (adaptive) headroom?.forWindow(overlapMs) else null
        launchOverlapLoop(token, incoming, startOutVol)
        onOverlapStateChanged()
        return true
    }

    /** Manual track-switch dual-deck overlapping equal-power crossfade. */
    fun beginManualOverlapCrossfade(
        outgoing: ExoPlayer,
        incoming: ExoPlayer,
        fadeOutMs: Long = manualCrossfadeWindowMs(crossfadeDurationSeconds),
        fadeInMs: Long = (fadeOutMs * 0.85f).toLong().coerceAtLeast(900L),
        onOverlapFinished: () -> Unit = {},
    ) {
        crossfadeJob?.cancel()
        crossfadeJob = null
        crossfadePaused = false
        crossfadeProgress = 0f
        overlapGain = null
        crossfadePrimary = null
        crossfadeOnFinished = null
        releaseOutgoingDeckOnly()
        releasePreArmedIncoming()

        rampJob?.cancel()
        rampJob = null
        pendingFadeIn = null
        isFadingOutToPause = false
        outroAttenuated = false
        preArmFailedKey = null

        val rawOutVol = (outgoing.volume / externalVolumeScale.coerceAtLeast(0.05f)).coerceIn(0f, 1f)
        val startOutVol = rawOutVol.takeIf { it > 0.04f } ?: 1f
        writePrimaryVolume(incoming, 0f)

        outgoingPlayer = outgoing
        crossfadePrimary = incoming
        crossfadeDurationMs = fadeOutMs.coerceAtLeast(600L)
        crossfadeProgress = 0f
        crossfadePaused = false
        crossfadeOnFinished = onOverlapFinished

        val endWatcher = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (outgoingPlayer !== outgoing) return
                if (playbackState == Player.STATE_ENDED) {
                    releaseOutgoingDeckOnly()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (outgoingPlayer !== outgoing) return
                releaseOutgoingDeckOnly()
            }
        }
        outgoingListener = endWatcher
        outgoing.addListener(endWatcher)

        val token = ++generation
        val outDurationMs = fadeOutMs.coerceAtLeast(600L)
        val inDurationMs = fadeInMs.coerceAtLeast(600L)
        val outStartTime = nowMs()
        var inStartTime: Long? = if (incoming.isPlaying) outStartTime else null
        logOverlapStart("event=manual_crossfade_start outMs=$outDurationMs inMs=$inDurationMs")

        crossfadeJob = scope.launch {
            try {
                while (token == generation) {
                    val now = nowMs()
                    val outElapsed = (now - outStartTime).coerceAtLeast(0L)
                    val outProgress = (outElapsed.toFloat() / outDurationMs.toFloat()).coerceIn(0f, 1f)
                    crossfadeProgress = outProgress

                    val outDeck = outgoingPlayer
                    if (outDeck != null) {
                        if (outProgress >= 1f || outDeck.playbackState == Player.STATE_ENDED) {
                            releaseOutgoingDeckOnly()
                        } else {
                            writeOutgoingVolume(outDeck, startOutVol * equalPowerFadeOutGain(outProgress))
                        }
                    }

                    if (inStartTime == null && incoming.isPlaying) {
                        inStartTime = now
                    }
                    val startedAt = inStartTime
                    var inDone = false
                    if (startedAt != null) {
                        val inElapsed = (now - startedAt).coerceAtLeast(0L)
                        val inProgress = (inElapsed.toFloat() / inDurationMs.toFloat()).coerceIn(0f, 1f)
                        writePrimaryVolume(incoming, equalPowerFadeInGain(inProgress))
                        inDone = inProgress >= 1f
                    } else {
                        writePrimaryVolume(incoming, 0f)
                    }

                    val outDone = outgoingPlayer == null && outProgress >= 1f
                    if (outDone) {
                        if (inDone) break
                        if (startedAt == null) {
                            val cb = crossfadeOnFinished
                            crossfadeJob = null
                            crossfadePrimary = null
                            crossfadeOnFinished = null
                            crossfadeProgress = 0f
                            if (incoming.playWhenReady) {
                                pendingFadeIn = PendingFadeIn(incoming, inDurationMs, 0f, false, armedAtMs = nowMs())
                                if (incoming.isPlaying) {
                                    onPlaybackStarted(incoming)
                                }
                            } else {
                                runCatching { writePrimaryVolume(incoming, 1f) }
                            }
                            onOverlapStateChanged()
                            cb?.invoke()
                            return@launch
                        }
                    }
                    delay(AUDIO_FADE_STEP_MS)
                }
                if (token == generation) {
                    finishOverlapCrossfade()
                }
            } finally {
                if (token == generation && !crossfadePaused && !isFadingOutToPause) {
                    crossfadeJob = null
                    onOverlapStateChanged()
                }
            }
        }
        onOverlapStateChanged()
    }

    private fun launchOverlapLoop(
        token: Long,
        incoming: Player,
        startOutVol: Float,
    ) {
        crossfadeJob?.cancel()
        crossfadeJob = scope.launch {
            try {
                runOverlapLoop(token, incoming, startOutVol)
            } finally {
                if (token == generation && !crossfadePaused && !isFadingOutToPause) {
                    crossfadeJob = null
                }
            }
        }
    }

    private suspend fun runOverlapLoop(
        token: Long,
        incoming: Player,
        startOutVol: Float,
    ) {
        val durationMs = crossfadeDurationMs.coerceAtLeast(500L)
        val initialProgress = crossfadeProgress.coerceIn(0f, 1f)
        val startTime = nowMs()
        var incomingStarted = incoming.isPlaying || initialProgress > 0f
        var incomingStartProgress = 0f
        while (token == generation) {
            val elapsed = (nowMs() - startTime).coerceAtLeast(0L)
            val progress = (initialProgress + elapsed.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
            crossfadeProgress = progress
            val sharedGain = overlapGain?.at(progress) ?: crossfadeAntiClipHeadroom(progress)

            val outDeck = outgoingPlayer
            if (outDeck != null) {
                if (outDeck.playbackState == Player.STATE_ENDED) {
                    releaseOutgoingDeckOnly()
                } else {
                    writeOutgoingVolume(outDeck, sharedGain * startOutVol * equalPowerFadeOutGain(progress))
                }
            }

            if (!incomingStarted && incoming.isPlaying) {
                incomingStarted = true
                incomingStartProgress = progress
            }
            val inProgress = if (!incomingStarted) {
                0f
            } else {
                val span = (1f - incomingStartProgress).coerceAtLeast(0.15f)
                ((progress - incomingStartProgress) / span).coerceIn(0f, 1f)
            }
            writePrimaryVolume(incoming, sharedGain * equalPowerFadeInGain(inProgress))

            if (progress >= 1f) break
            delay(AUDIO_FADE_STEP_MS)
        }
        if (token == generation) {
            finishOverlapCrossfade()
        }
    }

    /**
     * Smoothly fades BOTH active crossfade decks down to 0 over [AUDIO_FADE_CROSSFADE_PAUSE_MS],
     * then pauses both while preserving [crossfadeProgress] so resume continues seamlessly.
     */
    fun pauseActiveCrossfade(primaryPlayer: Player, onPaused: () -> Unit = {}): Boolean {
        if (!isOverlapCrossfadeActive) return false
        val outDeck = outgoingPlayer
        if (outDeck == null) {
            cancelOverlapAndPreArmed(primaryPlayer, restoreVolume = false)
            return false
        }
        val token = ++generation
        crossfadeJob?.cancel()
        crossfadeJob = null
        crossfadePrimary = primaryPlayer
        val scale = externalVolumeScale.coerceAtLeast(0.05f)
        val startOut = (outDeck.volume / scale).coerceIn(0f, 1f)
        val startIn = (primaryPlayer.volume / scale).coerceIn(0f, 1f)
        if (!enabled || (startOut <= 0.03f && startIn <= 0.03f)) {
            isFadingOutToPause = false
            crossfadePaused = true
            runCatching {
                outDeck.pause()
                primaryPlayer.pause()
                val sharedGain = overlapGain?.at(crossfadeProgress) ?: 1f
                writeOutgoingVolume(outDeck, sharedGain * equalPowerFadeOutGain(crossfadeProgress))
                writePrimaryVolume(primaryPlayer, sharedGain * equalPowerFadeInGain(crossfadeProgress))
            }
            onOverlapStateChanged()
            onPaused()
            return true
        }
        isFadingOutToPause = true
        onOverlapStateChanged()
        val startTime = nowMs()
        crossfadeJob = scope.launch {
            try {
                while (token == generation) {
                    val elapsed = (nowMs() - startTime).coerceAtLeast(0L)
                    val t = (elapsed.toFloat() / AUDIO_FADE_CROSSFADE_PAUSE_MS.toFloat()).coerceIn(0f, 1f)
                    val env = perceptualFadeOutGain(t)
                    runCatching {
                        writeOutgoingVolume(outDeck, startOut * env)
                        writePrimaryVolume(primaryPlayer, startIn * env)
                    }
                    if (t >= 1f) break
                    delay(AUDIO_FADE_STEP_MS)
                }
                if (token == generation) {
                    isFadingOutToPause = false
                    crossfadePaused = true
                    runCatching {
                        outDeck.pause()
                        primaryPlayer.pause()
                        writeOutgoingVolume(outDeck, 0f)
                        writePrimaryVolume(primaryPlayer, 0f)
                    }
                    onOverlapStateChanged()
                    onPaused()
                }
            } finally {
                if (token == generation) {
                    isFadingOutToPause = false
                    crossfadeJob = null
                    onOverlapStateChanged()
                }
            }
        }
        return true
    }

    /** Smoothly ramps BOTH mid-crossfade decks back up to their frozen proportions and continues the blend. */
    fun resumeActiveCrossfade(primaryPlayer: Player): Boolean {
        val outDeck = outgoingPlayer
        val midCrossfadePausing = isFadingOutToPause && (outDeck != null || crossfadePrimary === primaryPlayer)
        if (!crossfadePaused && !midCrossfadePausing) return false
        if (outDeck == null || !enabled || crossfadeProgress >= 0.98f || crossfadePrimary !== primaryPlayer) {
            cancelAll(primaryPlayer, restoreVolume = false)
            if (primaryPlayer.isPlaying) {
                onPlaybackStarted(primaryPlayer)
                return true
            }
            return false
        }
        val token = ++generation
        crossfadeJob?.cancel()
        crossfadePaused = false
        isFadingOutToPause = false
        crossfadePrimary = primaryPlayer
        val sharedGain = overlapGain?.at(crossfadeProgress) ?: 1f
        val targetOut = sharedGain * equalPowerFadeOutGain(crossfadeProgress)
        val targetIn = sharedGain * equalPowerFadeInGain(crossfadeProgress)
        val floorOut = targetOut * AUDIO_FADE_RESUME_START_GAIN
        val floorIn = targetIn * AUDIO_FADE_RESUME_START_GAIN
        val scale = externalVolumeScale.coerceAtLeast(0.05f)
        val startOut = if (midCrossfadePausing) (outDeck.volume / scale).coerceIn(floorOut, targetOut) else floorOut
        val startIn = if (midCrossfadePausing) (primaryPlayer.volume / scale).coerceIn(floorIn, targetIn) else floorIn
        runCatching {
            writePrimaryVolume(primaryPlayer, startIn)
            primaryPlayer.play()
            if (primaryPlayer.playWhenReady) {
                writeOutgoingVolume(outDeck, startOut)
                outDeck.play()
            }
        }
        val startTime = nowMs()
        crossfadeJob = scope.launch {
            try {
                while (token == generation) {
                    val elapsed = (nowMs() - startTime).coerceAtLeast(0L)
                    val t = (elapsed.toFloat() / AUDIO_FADE_CROSSFADE_RESUME_MS.toFloat()).coerceIn(0f, 1f)
                    val env = resumeSwellFactor(t)
                    runCatching {
                        writeOutgoingVolume(outDeck, startOut + (targetOut - startOut) * env)
                        writePrimaryVolume(primaryPlayer, startIn + (targetIn - startIn) * env)
                    }
                    if (t >= 1f) break
                    delay(AUDIO_FADE_STEP_MS)
                }
                if (token == generation) {
                    runOverlapLoop(token, primaryPlayer, startOutVol = 1f)
                }
            } finally {
                if (token == generation && !crossfadePaused && !isFadingOutToPause) {
                    crossfadeJob = null
                    onOverlapStateChanged()
                }
            }
        }
        onOverlapStateChanged()
        return true
    }

    private fun finishOverlapCrossfade() {
        val primary = crossfadePrimary
        val finishedCallback = crossfadeOnFinished
        crossfadeJob?.cancel()
        crossfadeJob = null
        crossfadePaused = false
        isFadingOutToPause = false
        crossfadeProgress = 0f
        overlapGain = null
        crossfadePrimary = null
        crossfadeOnFinished = null
        runCatching { writePrimaryVolume(primary, 1f) }
        releaseOutgoingDeckOnly()
        onOverlapStateChanged()
        finishedCallback?.invoke()
    }

    private fun releaseOutgoingDeckOnly() {
        adaptiveOverlap = false
        val deck = outgoingPlayer
        val listener = outgoingListener
        outgoingPlayer = null
        outgoingListener = null
        if (deck != null) {
            runCatching {
                if (listener != null) deck.removeListener(listener)
                deck.volume = 0f
                deck.stop()
                deck.release()
            }
        }
    }

    fun releasePreArmedIncoming() {
        val holder = preArmed
        preArmed = null
        if (holder != null) {
            runCatching {
                holder.listener?.let { holder.player.removeListener(it) }
                holder.player.volume = 0f
                holder.player.stop()
                holder.player.release()
            }
        }
    }

    /** Arms a zero-volume start so track introductions glide smoothly in instead of snapping abruptly. */
    fun armFadeIn(player: Player?, durationMs: Long) {
        armFadeInInternal(player, durationMs, startGain = 0f, useResumeCurve = false)
    }

    /** Arms a short, non-zero play/resume swell ([AUDIO_FADE_RESUME_START_GAIN] -> `1.0`). */
    fun armResumeFadeIn(player: Player?, durationMs: Long = AUDIO_FADE_RESUME_MS) {
        armFadeInInternal(player, durationMs, startGain = AUDIO_FADE_RESUME_START_GAIN, useResumeCurve = true)
    }

    private fun armFadeInInternal(
        player: Player?,
        durationMs: Long,
        startGain: Float,
        useResumeCurve: Boolean,
    ) {
        if (player == null) return
        if (isOverlapCrossfadeActive) return
        if (!enabled || durationMs <= 0L) {
            cancelAll(player, restoreVolume = true)
            return
        }
        generation++
        rampJob?.cancel()
        rampJob = null
        isFadingOutToPause = false
        outroAttenuated = false
        val safeStart = startGain.coerceIn(0f, 1f)
        pendingFadeIn = PendingFadeIn(player, durationMs, safeStart, useResumeCurve, armedAtMs = nowMs())
        writePrimaryVolume(player, safeStart)
    }

    /** Consumes only a matching pending fade-in when [player] is already reporting `isPlaying == true`. */
    fun startPendingFadeIfPlaying(player: Player) {
        if (isOverlapCrossfadeActive) return
        val armed = pendingFadeIn?.takeIf { it.player === player } ?: return
        if (!player.isPlaying) return
        pendingFadeIn = null
        if (!enabled) {
            writePrimaryVolume(player, 1f)
            return
        }
        val scale = externalVolumeScale.coerceAtLeast(0.05f)
        val currentLogical = (player.volume / scale).coerceIn(0f, 1f)
        val from = if (armed.useResumeCurve) maxOf(currentLogical, armed.startGain) else currentLogical
        if (armed.useResumeCurve) writePrimaryVolume(player, from)
        startRamp(
            player,
            from = from,
            to = 1f,
            durationMs = armed.durationMs,
            fadeIn = true,
            useResumeCurve = armed.useResumeCurve,
        )
    }

    /** Triggered once ExoPlayer reports `isPlaying == true`: ramps any armed fade-in smoothly to `1.0`. */
    fun onPlaybackStarted(player: Player) {
        if (isOverlapCrossfadeActive) return
        val armed = pendingFadeIn?.takeIf { it.player === player }
        if (armed != null) pendingFadeIn = null
        if (!enabled) {
            writePrimaryVolume(player, 1f)
            return
        }
        val scale = externalVolumeScale.coerceAtLeast(0.05f)
        val currentLogical = (player.volume / scale).coerceIn(0f, 1f)
        if (armed != null) {
            val from = if (armed.useResumeCurve) {
                maxOf(currentLogical, armed.startGain)
            } else {
                currentLogical
            }
            if (armed.useResumeCurve) writePrimaryVolume(player, from)
            startRamp(
                player,
                from = from,
                to = 1f,
                durationMs = armed.durationMs,
                fadeIn = true,
                useResumeCurve = armed.useResumeCurve,
            )
        } else if (!isRampActive && outroAttenuated) {
            outroAttenuated = false
            val from = maxOf(currentLogical, AUDIO_FADE_RESUME_START_GAIN)
            writePrimaryVolume(player, from)
            startRamp(player, from = from, to = 1f, durationMs = AUDIO_FADE_RESUME_MS, fadeIn = true, useResumeCurve = true)
        } else if (!isRampActive && currentLogical < 0.99f) {
            val from = maxOf(currentLogical, AUDIO_FADE_RESUME_START_GAIN)
            writePrimaryVolume(player, from)
            startRamp(player, from = from, to = 1f, durationMs = AUDIO_FADE_RESUME_MS, fadeIn = true, useResumeCurve = true)
        }
    }

    /** Anti-click seek transition; releases any pre-armed incoming or outgoing overlap deck cleanly. */
    fun onManualSeek(player: Player?) {
        if (isOverlapCrossfadeActive || preArmed != null) {
            cancelOverlapAndPreArmed(player, restoreVolume = true)
        }
        preArmFailedKey = null
        if (player == null || !enabled || isFadingOutToPause) return
        if (outroAttenuated) outroAttenuated = false
        if (player.isPlaying) {
            writePrimaryVolume(player, 0.45f)
            startRamp(player, from = 0.45f, to = 1f, durationMs = AUDIO_FADE_SEEK_IN_MS, fadeIn = true, useResumeCurve = true)
        }
    }

    /** Smoothly fades out over [durationMs] before invoking [onComplete]. */
    fun fadeOutAndThen(
        player: Player?,
        durationMs: Long,
        forPause: Boolean = false,
        onComplete: () -> Unit,
    ) {
        if (forPause && player != null && pauseActiveCrossfade(player, onPaused = onComplete)) {
            return
        }
        if (!forPause && (isOverlapCrossfadeActive || preArmed != null)) {
            cancelOverlapAndPreArmed(player, restoreVolume = false)
        }
        val currentVol = player?.volume?.coerceIn(0f, 1f) ?: 0f
        if (!enabled || player == null || !player.isPlaying || currentVol <= 0.04f || durationMs <= 0L ||
            isFadingOutToPause || (!forPause && isRampActive)
        ) {
            cancelAll(player, restoreVolume = !forPause && !isRampActive)
            onComplete()
            if (forPause) writePrimaryVolume(player, 1f)
            return
        }
        val token = ++generation
        rampJob?.cancel()
        pendingFadeIn = null
        outroAttenuated = false
        isFadingOutToPause = forPause
        val scale = externalVolumeScale.coerceAtLeast(0.05f)
        val startLogical = (currentVol / scale).coerceIn(0f, 1f)
        val startTime = nowMs()
        rampJob = scope.launch {
            try {
                while (token == generation) {
                    val elapsed = (nowMs() - startTime).coerceAtLeast(0L)
                    val progress = (elapsed.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                    writePrimaryVolume(player, startLogical * perceptualFadeOutGain(progress))
                    if (progress >= 1f) break
                    delay(AUDIO_FADE_STEP_MS)
                }
                if (token == generation) {
                    isFadingOutToPause = false
                    onComplete()
                    if (forPause) writePrimaryVolume(player, 1f)
                }
            } finally {
                if (token == generation) {
                    isFadingOutToPause = false
                    rampJob = null
                }
            }
        }
    }

    /** Fades out the currently playing outgoing stream asynchronously while an online URL resolves. */
    fun fadeOutOutgoingAsync(
        player: Player?,
        durationMs: Long = AUDIO_FADE_MANUAL_SWITCH_OUT_MS,
        onSilent: () -> Unit,
    ) {
        cancelOverlapAndPreArmed(player, restoreVolume = false)
        fadeOutAndThen(player, durationMs, forPause = false, onComplete = onSilent)
    }

    /** Fallback outro envelope when dual-deck overlap could not engage. */
    fun updateFallbackOutroEnvelope(
        player: Player,
        positionMs: Long,
        durationMs: Long,
        eligibleForCrossfade: Boolean,
    ): Boolean {
        if (!enabled || isOverlapCrossfadeActive || isRampActive || isFadingOutToPause || pendingFadeIn != null) {
            return false
        }
        if (!eligibleForCrossfade || durationMs < AUDIO_FADE_MIN_TRACK_MS) {
            if (outroAttenuated) {
                outroAttenuated = false
                val scale = externalVolumeScale.coerceAtLeast(0.05f)
                startRamp(player, from = (player.volume / scale).coerceIn(0f, 1f), to = 1f, durationMs = 160L, fadeIn = true)
            }
            return false
        }
        val remainingMs = (durationMs - positionMs).coerceAtLeast(0L)
        if (remainingMs in 1..AUDIO_FADE_FALLBACK_OUTRO_MS) {
            outroAttenuated = true
            writePrimaryVolume(player, trackOutroFadeGain(positionMs, durationMs, AUDIO_FADE_FALLBACK_OUTRO_MS))
            return true
        }
        if (outroAttenuated && (remainingMs > AUDIO_FADE_FALLBACK_OUTRO_MS + 200L || positionMs > durationMs + 400L)) {
            outroAttenuated = false
            val scale = externalVolumeScale.coerceAtLeast(0.05f)
            startRamp(player, from = (player.volume / scale).coerceIn(0f, 1f), to = 1f, durationMs = 160L, fadeIn = true)
        }
        return false
    }

    private fun cancelOverlapAndPreArmed(
        player: Player?,
        restoreVolume: Boolean,
    ) {
        val finishedCallback = crossfadeOnFinished
        crossfadeJob?.cancel()
        crossfadeJob = null
        crossfadePaused = false
        crossfadeProgress = 0f
        overlapGain = null
        crossfadePrimary = null
        crossfadeOnFinished = null
        releaseOutgoingDeckOnly()
        releasePreArmedIncoming()
        if (restoreVolume) {
            runCatching { writePrimaryVolume(player, 1f) }
        }
        onOverlapStateChanged()
        finishedCallback?.invoke()
    }

    /** Immediately stops any running fade, crossfade, and releases any outgoing/pre-armed deck. */
    fun cancelAll(
        player: Player?,
        restoreVolume: Boolean = true,
    ) {
        generation++
        rampJob?.cancel()
        rampJob = null
        pendingFadeIn = null
        isFadingOutToPause = false
        outroAttenuated = false
        preArmFailedKey = null
        cancelOverlapAndPreArmed(player, restoreVolume)
    }

    private fun startRamp(
        player: Player,
        from: Float,
        to: Float,
        durationMs: Long,
        fadeIn: Boolean,
        useResumeCurve: Boolean = false,
    ) {
        val token = ++generation
        rampJob?.cancel()
        isFadingOutToPause = false
        val startTime = nowMs()
        rampJob = scope.launch {
            try {
                while (token == generation) {
                    val elapsed = (nowMs() - startTime).coerceAtLeast(0L)
                    val progress = (elapsed.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                    val factor = when {
                        fadeIn && useResumeCurve -> resumeSwellFactor(progress)
                        fadeIn -> perceptualFadeInGain(progress)
                        else -> 1f - perceptualFadeOutGain(progress)
                    }
                    writePrimaryVolume(player, from + (to - from) * factor)
                    if (progress >= 1f) break
                    delay(AUDIO_FADE_STEP_MS)
                }
                if (token == generation) {
                    writePrimaryVolume(player, to)
                }
            } finally {
                if (token == generation) {
                    rampJob = null
                }
            }
        }
    }
}
