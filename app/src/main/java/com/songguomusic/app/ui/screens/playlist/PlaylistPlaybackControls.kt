package com.songguomusic.app.ui.screens.playlist

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.matchesPlatformTrack
import com.songguomusic.app.data.prefs.PlaylistResumePoint
import com.songguomusic.app.data.prefs.resolvePlaylistResumeRow
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.ui.components.rememberQueuePlaybackPhase
import com.songguomusic.app.ui.components.shouldAnimateQueuePlayback
import com.songguomusic.app.ui.motion.LocalSongMotion
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// Play state belongs to the queue's origin. Locate is also useful when this exact track
// is in a second playlist. Never use title/artist similarity to pick a row.
internal fun playlistCurrentRow(songs: List<Song>, current: Song?, preferred: Int): Int {
    current ?: return -1
    if (songs.getOrNull(preferred)?.matchesPlatformTrack(current) == true) return preferred
    return songs.indexOfFirst { it.matchesPlatformTrack(current) }
}

internal fun playlistIsPlaying(key: String, origin: String?, playing: Boolean, row: Int) =
    playing && key == origin && row >= 0

internal fun playlistActivePlaybackRow(key: String, origin: String?, row: Int): Int =
    if (key == origin && row >= 0) row else -1

internal fun playlistResumeCandidateRow(
    songs: List<Song>,
    resumePoint: PlaylistResumePoint?,
    ownsQueue: Boolean,
    searchActive: Boolean,
): Int {
    if (ownsQueue || searchActive || resumePoint == null) return -1
    return resolvePlaylistResumeRow(songs, resumePoint)
}

internal fun playlistLocatorTargetRow(
    currentRow: Int,
    resumeRow: Int,
    ownsQueue: Boolean,
    searchActive: Boolean,
): Int {
    if (searchActive) return -1
    if (ownsQueue) return currentRow
    if (resumeRow >= 0) return resumeRow
    return currentRow
}

@Immutable
internal data class PlaylistResumeTarget(
    val rowIndex: Int,
    val song: Song,
    val locate: () -> Unit,
)

internal class PlaylistPlaybackBinding(private val player: PlayerController, val key: String) {
    val song = player.currentSong
    val origin = player.queuePlaylistKey
    val playing = player.isPlaying
    val index = player.currentQueuePosition
    val resumePoints = player.playlistResumePoints

    fun toggleIfCurrent(expected: Song, wasPlaying: Boolean) {
        if (origin.value != key || song.value?.matchesPlatformTrack(expected) != true ||
            playing.value != wasPlaying || player.onlineTransitionPending.value) return
        if (wasPlaying) player.pausePlayback() else if (!player.miniPlayPauseShowsPause.value) player.resumePlayback()
    }
}

internal class PlaylistPlaybackControls(
    val playing: Boolean,
    val ownsQueue: Boolean,
    val onPlay: () -> Unit,
    val locate: (() -> Unit)?,
    val locateDescription: String,
    val resumeTarget: PlaylistResumeTarget?,
    private val row: Int,
    private val highlightedRowState: State<Int>,
    private val flash: Animatable<Float, androidx.compose.animation.core.AnimationVector1D>,
    private val playbackPhaseState: State<Float>,
) {
    val activeRow: Int = if (ownsQueue && row >= 0) row else -1

    fun isCurrentRow(index: Int): Boolean = activeRow >= 0 && index == activeRow

    fun playbackPhase(): Float = playbackPhaseState.value

    fun highlight(index: Int): Modifier = if (index != highlightedRowState.value) Modifier else Modifier.drawBehind {
        val amount = flash.value
        if (amount > 0f) {
            val x = 6.dp.toPx()
            val y = 3.dp.toPx()
            drawRoundRect(Color.White.copy(alpha = .24f * amount), Offset(x, y),
                Size((size.width - x * 2).coerceAtLeast(0f), (size.height - y * 2).coerceAtLeast(0f)),
                CornerRadius(14.dp.toPx()))
        }
    }
}

@Composable
internal fun rememberPlaylistPlaybackControls(
    binding: PlaylistPlaybackBinding,
    songs: List<Song>,
    list: LazyListState,
    searchActive: Boolean,
    itemIndexOffset: Int = 0,
    onResume: ((Int, Song) -> Unit)? = null,
    onPlayAll: () -> Unit,
): PlaylistPlaybackControls {
    val current by binding.song.collectAsStateWithLifecycle()
    val origin by binding.origin.collectAsStateWithLifecycle()
    val playing by binding.playing.collectAsStateWithLifecycle()
    val queuePosition by binding.index.collectAsStateWithLifecycle()
    val resumePoints by binding.resumePoints.collectAsStateWithLifecycle()
    val track = current
    val row = remember(binding, songs, track, origin, queuePosition) {
        playlistCurrentRow(songs, track, if (origin == binding.key) queuePosition else -1)
    }
    val active = playlistIsPlaying(binding.key, origin, playing, row)
    val motion = LocalSongMotion.current
    val scope = rememberCoroutineScope()
    val flash = remember(list) { Animatable(0f) }
    val highlightedRow = remember(list) { mutableIntStateOf(-1) }
    var job by remember(list) { mutableStateOf<Job?>(null) }
    DisposableEffect(list, searchActive) { onDispose { job?.cancel() } }
    fun scrollAndFlash(targetRow: Int) {
        if (targetRow < 0) return
        highlightedRow.intValue = targetRow
        job?.cancel()
        job = scope.launch {
            flash.snapTo(0f)
            // Leave a little context above the track and clear the bottom mini-player.
            val info = list.layoutInfo
            val safeHeight = (info.viewportSize.height - info.afterContentPadding).coerceAtLeast(0)
            val itemHeight = info.visibleItemsInfo.firstOrNull()?.size ?: 0
            val inset = ((safeHeight - itemHeight) / 2).coerceAtLeast(0)
            val targetIndex = (targetRow + itemIndexOffset).coerceAtLeast(0)
            val visible = info.visibleItemsInfo.firstOrNull { it.index == targetIndex }
            if (visible == null || visible.offset < 0 || visible.offset + visible.size > safeHeight) {
                if (motion.spatialMotionEnabled) list.animateScrollToItem(targetIndex, -inset)
                else list.scrollToItem(targetIndex, -inset)
            }
            flash.animateTo(1f, motion.optical(150))
            flash.animateTo(0f, motion.optical(680))
        }
    }
    val activeRow = playlistActivePlaybackRow(binding.key, origin, row)
    val ownsQueue = activeRow >= 0
    val resumePoint = resumePoints[binding.key]
    val resumeRow = remember(songs, resumePoint, ownsQueue, searchActive) {
        playlistResumeCandidateRow(songs, resumePoint, ownsQueue, searchActive)
    }
    val resumeTarget = remember(songs, resumeRow, itemIndexOffset, list, motion) {
        songs.getOrNull(resumeRow)?.let { song ->
            PlaylistResumeTarget(
                rowIndex = resumeRow,
                song = song,
                locate = { scrollAndFlash(resumeRow) },
            )
        }
    }
    val locatorRow = playlistLocatorTargetRow(row, resumeRow, ownsQueue, searchActive)
    val locatingResume = !ownsQueue && resumeRow >= 0 && locatorRow == resumeRow
    val locate: (() -> Unit)? = if (locatorRow < 0) null else {
        { scrollAndFlash(locatorRow) }
    }
    val locateDescription = if (locatingResume) "定位到上次播放歌曲" else "定位到当前歌曲"
    val activeRowVisible by remember(list, activeRow, searchActive, itemIndexOffset) {
        derivedStateOf {
            if (activeRow < 0) false
            else if (searchActive) list.layoutInfo.visibleItemsInfo.isNotEmpty()
            else {
                val targetIndex = activeRow + itemIndexOffset
                list.layoutInfo.visibleItemsInfo.any { it.index == targetIndex }
            }
        }
    }
    val playbackPhase = rememberQueuePlaybackPhase(
        animate = shouldAnimateQueuePlayback(
            currentItemVisible = activeRowVisible,
            isPlaying = active,
            scrolling = list.isScrollInProgress,
            motionAllowed = motion.animationsEnabled,
        ),
        songKey = track?.stableKey,
    )
    return PlaylistPlaybackControls(
        playing = active,
        ownsQueue = ownsQueue,
        onPlay = {
            if (ownsQueue && track != null) {
                binding.toggleIfCurrent(track, active)
            } else if (resumeTarget != null && onResume != null) {
                onResume(resumeTarget.rowIndex, resumeTarget.song)
            } else if (binding.origin.value == origin && binding.song.value == track) {
                onPlayAll()
            }
        },
        locate = locate,
        locateDescription = locateDescription,
        resumeTarget = resumeTarget,
        row = row,
        highlightedRowState = highlightedRow,
        flash = flash,
        playbackPhaseState = playbackPhase,
    )
}
