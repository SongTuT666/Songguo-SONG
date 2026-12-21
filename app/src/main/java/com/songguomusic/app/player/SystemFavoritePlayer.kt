package com.songguomusic.app.player

import android.os.Bundle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.HeartRating
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.FlagSet
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi

/** Publishes the real favorite as standard heart metadata without replacing a playing item. */
@UnstableApi
open class SystemFavoritePlayer(player: Player) : ForwardingPlayer(player) {
    private var favorite = SystemFavoriteState.Empty
    private var liveMetadata = SystemLiveMetadataState.Empty
    private val listeners = linkedMapOf<Player.Listener, Player.Listener>()
    private var cachedMetaBase: MediaMetadata? = null
    private var cachedMetaItemId: String? = null
    private var cachedMetaRowKey: String? = null
    private var cachedMetaFav: SystemFavoriteState = SystemFavoriteState.Empty
    private var cachedMetaLive: SystemLiveMetadataState = SystemLiveMetadataState.Empty
    private var cachedMetaResult: MediaMetadata? = null
    private var cachedItemBase: MediaItem? = null
    private var cachedItemFav: SystemFavoriteState = SystemFavoriteState.Empty
    private var cachedItemLive: SystemLiveMetadataState = SystemLiveMetadataState.Empty
    private var cachedItemResult: MediaItem? = null

    /** Subclasses that augment available commands (e.g. online queue navigation) transform listener events too. */
    protected open fun transformAvailableCommands(commands: Player.Commands): Player.Commands = commands

    override fun getCurrentMediaItem(): MediaItem? {
        val base = super.getCurrentMediaItem() ?: return null
        if (base === cachedItemBase && favorite == cachedItemFav && liveMetadata == cachedItemLive) {
            cachedItemResult?.let { return it }
        }
        val overlaid = base.withSystemOverlays()
        cachedItemBase = base
        cachedItemFav = favorite
        cachedItemLive = liveMetadata
        cachedItemResult = overlaid
        return overlaid
    }

    override fun getMediaMetadata(): MediaMetadata {
        val base = super.getMediaMetadata()
        val item = super.getCurrentMediaItem()
        val itemId = item?.mediaId
        val rowKey = item?.mediaMetadata?.extras?.getString(SYSTEM_FAVORITE_ROW_KEY)
        if (base === cachedMetaBase &&
            itemId == cachedMetaItemId &&
            rowKey == cachedMetaRowKey &&
            favorite == cachedMetaFav &&
            liveMetadata == cachedMetaLive
        ) {
            cachedMetaResult?.let { return it }
        }
        val overlaid = base.withSystemOverlays(item)
        cachedMetaBase = base
        cachedMetaItemId = itemId
        cachedMetaRowKey = rowKey
        cachedMetaFav = favorite
        cachedMetaLive = liveMetadata
        cachedMetaResult = overlaid
        return overlaid
    }

    internal fun updateFavoriteState(state: SystemFavoriteState) {
        if (favorite == state) return
        val previousMetadata = mediaMetadata
        favorite = state
        val updatedMetadata = mediaMetadata
        if (previousMetadata == updatedMetadata) return
        notifyMetadataChanged(updatedMetadata)
    }

    internal fun updateLiveMetadata(state: SystemLiveMetadataState) {
        if (liveMetadata == state) return
        liveMetadata = state
        notifyMetadataChanged(mediaMetadata)
    }

    private fun notifyMetadataChanged(updatedMetadata: MediaMetadata) {
        val recipients = listeners.toList()
        recipients.forEach { (listener, bridge) ->
            if (listeners[listener] === bridge) listener.onMediaMetadataChanged(updatedMetadata)
        }
        val events = Player.Events(FlagSet.Builder().add(Player.EVENT_MEDIA_METADATA_CHANGED).build())
        recipients.forEach { (listener, bridge) ->
            if (listeners[listener] === bridge) listener.onEvents(this, events)
        }
    }

    override fun addListener(listener: Player.Listener) {
        if (listeners.containsKey(listener)) return
        // Kotlin interface delegation skips these Java default methods. Forward every callback
        // explicitly so wrapping metadata never swallows a real playback, focus, or queue event.
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        val bridge = object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) =
                listener.onTimelineChanged(timeline, reason)

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                listener.onMediaItemTransition(mediaItem?.withSystemOverlays(), reason)
            }

            override fun onTracksChanged(tracks: Tracks) = listener.onTracksChanged(tracks)

            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                listener.onMediaMetadataChanged(
                    mediaMetadata.withSystemOverlays(super@SystemFavoritePlayer.getCurrentMediaItem())
                )
            }

            override fun onEvents(player: Player, events: Player.Events) {
                listener.onEvents(this@SystemFavoritePlayer, events)
            }

            override fun onPlaylistMetadataChanged(mediaMetadata: MediaMetadata) =
                listener.onPlaylistMetadataChanged(mediaMetadata)

            override fun onIsLoadingChanged(isLoading: Boolean) = listener.onIsLoadingChanged(isLoading)

            override fun onLoadingChanged(isLoading: Boolean) = listener.onLoadingChanged(isLoading)

            override fun onAvailableCommandsChanged(availableCommands: Player.Commands) =
                listener.onAvailableCommandsChanged(transformAvailableCommands(availableCommands))

            override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) =
                listener.onTrackSelectionParametersChanged(parameters)

            override fun onPlayerStateChanged(playWhenReady: Boolean, playbackState: Int) =
                listener.onPlayerStateChanged(playWhenReady, playbackState)

            override fun onPlaybackStateChanged(playbackState: Int) =
                listener.onPlaybackStateChanged(playbackState)

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) =
                listener.onPlayWhenReadyChanged(playWhenReady, reason)

            override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) =
                listener.onPlaybackSuppressionReasonChanged(playbackSuppressionReason)

            override fun onIsPlayingChanged(isPlaying: Boolean) = listener.onIsPlayingChanged(isPlaying)

            override fun onRepeatModeChanged(repeatMode: Int) = listener.onRepeatModeChanged(repeatMode)

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) =
                listener.onShuffleModeEnabledChanged(shuffleModeEnabled)

            override fun onPlayerError(error: PlaybackException) = listener.onPlayerError(error)

            override fun onPlayerErrorChanged(error: PlaybackException?) = listener.onPlayerErrorChanged(error)

            override fun onPositionDiscontinuity(reason: Int) = listener.onPositionDiscontinuity(reason)

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int,
            ) = listener.onPositionDiscontinuity(oldPosition, newPosition, reason)

            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) =
                listener.onPlaybackParametersChanged(playbackParameters)

            override fun onSeekBackIncrementChanged(seekBackIncrementMs: Long) =
                listener.onSeekBackIncrementChanged(seekBackIncrementMs)

            override fun onSeekForwardIncrementChanged(seekForwardIncrementMs: Long) =
                listener.onSeekForwardIncrementChanged(seekForwardIncrementMs)

            override fun onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs: Long) =
                listener.onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs)

            override fun onAudioSessionIdChanged(audioSessionId: Int) = listener.onAudioSessionIdChanged(audioSessionId)

            override fun onAudioAttributesChanged(audioAttributes: AudioAttributes) =
                listener.onAudioAttributesChanged(audioAttributes)

            override fun onVolumeChanged(volume: Float) = listener.onVolumeChanged(volume)

            override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) =
                listener.onSkipSilenceEnabledChanged(skipSilenceEnabled)

            override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) = listener.onDeviceInfoChanged(deviceInfo)

            override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) =
                listener.onDeviceVolumeChanged(volume, muted)

            override fun onVideoSizeChanged(videoSize: VideoSize) = listener.onVideoSizeChanged(videoSize)

            override fun onSurfaceSizeChanged(width: Int, height: Int) = listener.onSurfaceSizeChanged(width, height)

            override fun onRenderedFirstFrame() = listener.onRenderedFirstFrame()

            override fun onCues(cues: List<Cue>) = listener.onCues(cues)

            override fun onCues(cueGroup: CueGroup) = listener.onCues(cueGroup)

            override fun onMetadata(metadata: Metadata) = listener.onMetadata(metadata)
        }
        listeners[listener] = bridge
        // ForwardingPlayer wraps this bridge so all event batches still refer to this player.
        super.addListener(bridge)
    }

    override fun removeListener(listener: Player.Listener) {
        listeners.remove(listener)?.let { super.removeListener(it) }
    }

    private fun MediaItem.withSystemOverlays(): MediaItem =
        buildUpon().setMediaMetadata(mediaMetadata.withSystemOverlays(this)).build()

    private fun MediaMetadata.withSystemOverlays(item: MediaItem?): MediaMetadata {
        val target = favorite.target
        val liked = favorite.liked?.takeIf {
            target != null && item?.mediaId == target.songKey &&
                item.mediaMetadata.extras?.getString(SYSTEM_FAVORITE_ROW_KEY) == target.rowKey
        }
        val live = liveMetadata
        val matchesLiveSong = live.songKey != null && item?.mediaId == live.songKey
        val nextExtras = extras?.let(::Bundle) ?: Bundle()
        var extrasTouched = false

        if (matchesLiveSong && !live.lyricInfoJson.isNullOrBlank()) {
            nextExtras.putString(SESSION_LYRIC_INFO_KEY, live.lyricInfoJson)
            extrasTouched = true
        } else if (nextExtras.containsKey(SESSION_LYRIC_INFO_KEY)) {
            nextExtras.remove(SESSION_LYRIC_INFO_KEY)
            extrasTouched = true
        }

        if (matchesLiveSong && !live.wholeLrc.isNullOrBlank()) {
            nextExtras.putString(FRAMEWORK_LYRICS_KEY, live.wholeLrc)
            extrasTouched = true
        } else if (nextExtras.containsKey(FRAMEWORK_LYRICS_KEY)) {
            nextExtras.remove(FRAMEWORK_LYRICS_KEY)
            extrasTouched = true
        }

        val effectiveCarWhole = live.carWholeLrc ?: live.wholeLrc
        if (matchesLiveSong && live.includeCarLine && !effectiveCarWhole.isNullOrBlank()) {
            nextExtras.putString(UCAR_LYRICS_WHOLE_KEY, effectiveCarWhole)
            nextExtras.putLong(UCAR_LYRICS_STATUS_KEY, 0L)
            extrasTouched = true
        } else {
            if (nextExtras.containsKey(UCAR_LYRICS_WHOLE_KEY)) {
                nextExtras.remove(UCAR_LYRICS_WHOLE_KEY)
                extrasTouched = true
            }
            if (nextExtras.containsKey(UCAR_LYRICS_STATUS_KEY)) {
                nextExtras.remove(UCAR_LYRICS_STATUS_KEY)
                extrasTouched = true
            }
        }

        if (matchesLiveSong && live.includeCarLine) {
            nextExtras.putString(UCAR_LYRICS_LINE_KEY, live.currentLine.orEmpty())
            extrasTouched = true
        } else if (nextExtras.containsKey(UCAR_LYRICS_LINE_KEY)) {
            nextExtras.remove(UCAR_LYRICS_LINE_KEY)
            extrasTouched = true
        }

        if (live.vivoDevice) {
            nextExtras.putLong(VIVO_SUPPORT_EVENT_KEY, 31L)
            nextExtras.putLong(VIVO_LOOP_MODE_KEY, live.vivoLoopMode)
            extrasTouched = true
        } else {
            if (nextExtras.containsKey(VIVO_SUPPORT_EVENT_KEY)) {
                nextExtras.remove(VIVO_SUPPORT_EVENT_KEY)
                extrasTouched = true
            }
            if (nextExtras.containsKey(VIVO_LOOP_MODE_KEY)) {
                nextExtras.remove(VIVO_LOOP_MODE_KEY)
                extrasTouched = true
            }
        }

        val heartRating = liked?.let(::HeartRating) ?: HeartRating()
        val builder = buildUpon()
            .setUserRating(heartRating)
            .setOverallRating(heartRating)
        if (extrasTouched || extras != null) {
            builder.setExtras(nextExtras)
        }
        // Brief invisible zero-width title token when ColorOS native media-card lyrics are turned off
        // mid-song, causing ColorOS MediaSeedling to drop its cached `extra.lyric` before restoring clean title.
        if (matchesLiveSong && live.titleResetPulse) {
            val baseTitle = title?.toString().orEmpty()
            if (baseTitle.isNotEmpty() && !baseTitle.endsWith('\u200B')) {
                builder.setTitle("$baseTitle\u200B")
            }
        }
        // Media3 1.11 MediaMetadata.equals() ignores Bundle extras contents, which would cause
        // MediaSessionLegacyStub.updateMetadataIfChanged() to swallow async lyricInfo updates.
        // Setting `station` (compared by equals(), ignored by LegacyConversions) guarantees the
        // framework MediaSession receives every lyric/OEM metadata update without altering visible fields.
        if (live.revision > 0L) {
            builder.setStation("sg:${live.revision}")
        }
        val built = builder.build()
        // ColorOS 17 guard: preserve artworkData explicitly if buildUpon() ever drops it.
        if (artworkData != null && built.artworkData == null) {
            return built.buildUpon()
                .setArtworkData(artworkData, artworkDataType ?: MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                .build()
        }
        return built
    }
}
