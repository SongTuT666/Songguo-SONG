package com.songguomusic.app.ui.components

import java.util.concurrent.atomic.AtomicLong

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import com.songguomusic.app.ui.components.GlassDropdownMenuItem as DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import com.songguomusic.app.ui.components.GlassIconButton as IconButton
import androidx.compose.material3.MaterialTheme
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSongPlayerArtworkHidden
import com.songguomusic.app.ui.motion.LocalSurfaceOwner
import com.songguomusic.app.ui.screens.catalog.CatalogSongMenuItems
import com.songguomusic.app.ui.motion.rememberSongPlayerLaunch
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.surfaceControlSource
import kotlin.math.PI
import kotlin.math.cos

private val AccountPlaylistRowMoreId = AtomicLong(0L)
private val LightBackdropPlayingAccent = Color(0xFFB56A1E)

/** Shared song row for account playlists and the local music library. */
@Composable
fun AccountPlaylistSongRow(
    song: Song,
    isFavorite: Boolean,
    busy: Boolean,
    canRemoveFromCurrent: Boolean,
    onPlay: () -> Unit,
    onPlayNext: () -> Unit,
    onToggleFavorite: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onRemoveFromCurrent: () -> Unit,
    selectionMode: Boolean = false,
    canStartPlayback: () -> Boolean = { true },
    favoriteStatusKnown: Boolean = true,
    vipBadgeSong: Song = song,
    isCurrentTrack: Boolean = false,
    isPlaying: Boolean = false,
    playbackPhase: () -> Float = { 0f },
) {
    val qishui = song.source == MusicSource.QISHUI
    val unavailableReason = song.platformData["unplayable_reason"]?.takeIf { song.source != MusicSource.QQ && !qishui }
    val rowKey = remember(song) { song.platformRowKey() }
    val playerOriginToken = remember(rowKey, song.albumArtUri) { Any() }
    val launchPlayer = rememberSongPlayerLaunch(song, onPlay, playerOriginToken)
    val motion = LocalSongMotion.current
    val presence = animateFloatAsState(
        targetValue = if (isCurrentTrack) 1f else 0f,
        animationSpec = motion.optical(220),
        label = "playlistRowPlayingPresence",
    )
    val activity = animateFloatAsState(
        targetValue = if (isCurrentTrack && isPlaying) 1f else 0f,
        animationSpec = motion.fade(),
        label = "playlistRowPlayingActivity",
    )
    val darkInk = LocalGlassDarkInk.current
    val playingAccent = if (darkInk) LightBackdropPlayingAccent else QueueCurrentAccent
    val surfaceOwner = LocalSurfaceOwner.current
    val artworkHidden = surfaceOwner != null &&
        LocalSongPlayerArtworkHidden.current(surfaceOwner, song.stableKey, song.albumArtUri?.toString(), playerOriginToken)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(musicListRowHeight())
            .then(if (selectionMode) Modifier else Modifier.clickable(
                enabled = !busy && canStartPlayback(),
            ) {
                if (canStartPlayback()) launchPlayer()
            })
            .padding(
                start = MusicListRowMetrics.ArtworkStartPadding,
                end = if (selectionMode) MusicListRowMetrics.ArtworkStartPadding else 4.dp,
                top = MusicListRowMetrics.VerticalPadding,
                bottom = MusicListRowMetrics.VerticalPadding,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(MusicListRowMetrics.ArtworkSize)) {
            ArtworkImage(
                uri = song.albumArtUri,
                modifier = Modifier.matchParentSize(),
                cornerRadius = 11.dp,
                fallbackSeed = song.albumId,
                originSong = song,
                originInstance = playerOriginToken,
            )
            if ((isCurrentTrack || presence.value > 0.001f) && !artworkHidden) {
                Canvas(
                    Modifier
                        .matchParentSize()
                        .then(if (isCurrentTrack) Modifier.testTag("playlist_playing_indicator") else Modifier)
                        .graphicsLayer {
                            val p = presence.value
                            alpha = p
                            val s = 0.90f + 0.10f * p
                            scaleX = s
                            scaleY = s
                        },
                ) {
                    val progress = playbackPhase()
                    val act = activity.value
                    val pulse = (0.5f - 0.5f * cos(progress * (2f * PI.toFloat()))) * act
                    val corner = CornerRadius(11.dp.toPx())
                    drawRoundRect(
                        color = Color.Black.copy(alpha = 0.26f + 0.12f * act),
                        cornerRadius = corner,
                    )
                    val inset = 0.6.dp.toPx()
                    drawRoundRect(
                        color = QueueCurrentAccent.copy(alpha = 0.42f + 0.22f * pulse),
                        topLeft = Offset(inset, inset),
                        size = Size((size.width - inset * 2).coerceAtLeast(0f), (size.height - inset * 2).coerceAtLeast(0f)),
                        cornerRadius = corner,
                        style = Stroke((0.9f + 0.25f * pulse).dp.toPx()),
                    )
                    val barWidth = 2.6.dp.toPx()
                    val spacing = 5.8.dp.toPx()
                    val totalSpan = spacing * (QueueEqualizerBarCount - 1)
                    val startX = size.width * 0.5f - totalSpan * 0.5f
                    val centerY = size.height * 0.5f
                    val barColor = lerp(Color.White, QueueCurrentAccent, 0.30f).copy(alpha = 0.86f + 0.14f * act)
                    repeat(QueueEqualizerBarCount) { bar ->
                        val level = queueEqualizerLevel(bar, progress)
                        val barHeight = (4.2f + 15.8f * level * act).dp.toPx()
                        val x = startX + bar * spacing
                        drawLine(
                            color = barColor,
                            start = Offset(x, centerY - barHeight * 0.5f),
                            end = Offset(x, centerY + barHeight * 0.5f),
                            strokeWidth = barWidth,
                            cap = StrokeCap.Round,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        val baseTitleColor = LocalContentColor.current
        val resolvedPlayingTextColor = lerp(baseTitleColor, playingAccent, 0.80f)
        val titleColor = if (presence.value > 0.001f) {
            lerp(baseTitleColor, resolvedPlayingTextColor, presence.value)
        } else {
            Color.Unspecified
        }
        val baseArtistColor = MaterialTheme.colorScheme.onSurfaceVariant
        val artistColor = if (presence.value > 0.001f) {
            lerp(baseArtistColor, resolvedPlayingTextColor, presence.value)
        } else {
            baseArtistColor
        }
        Column(Modifier.weight(1f).padding(end = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = song.title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = titleColor,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).songMetadataMarquee(preserveLayoutDuringDecorativePause = true),
                )
                if (unavailableReason != null) {
                    Spacer(Modifier.width(5.dp))
                    Icon(
                        Icons.Filled.Lock,
                        contentDescription = unavailableReason,
                        modifier = Modifier.size(15.dp),
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = song.displayArtist,
                    style = MaterialTheme.typography.bodySmall,
                    color = artistColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).songMetadataMarquee(preserveLayoutDuringDecorativePause = true),
                )
                if (vipBadgeSong.requiresVipBadge()) {
                    Spacer(Modifier.width(5.dp))
                    SongVipBadge(vipBadgeSong)
                }
            }
        }
        if (selectionMode) return@Row
        val knownFavorite = isFavorite.takeIf { favoriteStatusKnown }
        val favoriteFeedback = rememberFavoriteCelebration(rowKey.takeIf { favoriteStatusKnown }, knownFavorite)
        IconButton(
            onClick = { favoriteFeedback.toggle(knownFavorite, onToggleFavorite) },
            elasticTap = true,
            enabled = !busy,
            modifier = Modifier.size(36.dp),
        ) {
            SoftLiquidIcon(
                glyph = if (isFavorite) {
                    SoftLiquidGlyph.FAVORITE_FILLED
                } else {
                    SoftLiquidGlyph.FAVORITE_OUTLINE
                },
                contentDescription = when {
                    !favoriteStatusKnown -> "读取红心状态并切换"
                    isFavorite -> "取消红心"
                    else -> "添加红心"
                },
                modifier = Modifier.size(21.dp).favoriteCelebration(favoriteFeedback),
                tint = if (isFavorite) {
                    SoftLiquidActiveTint
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
                },
            )
        }
        Box {
            var menuOpen by remember(rowKey) { mutableStateOf(false) }
            val moreKey = remember(rowKey) { "account-playlist-row-more:${AccountPlaylistRowMoreId.incrementAndGet()}" }
            val moreKeys = remember(moreKey) { listOf(moreKey) }
            val moreVisual = rememberSurfaceVisual(recordOnDemand = true)
            SideEffect {
                moreVisual.foreground = moreVisual
                if (menuOpen) moreVisual.captureArmed = true
            }
            IconButton(
                onClick = { menuOpen = true },
                enabled = !busy,
                trackSource = false,
                modifier = Modifier.size(36.dp).surfaceControlSource(moreVisual, moreKeys, 18.dp, embeddedIcon = true),
            ) {
                SongRowMoreGlyph(moreVisual, contentDescription = "更多", modifier = Modifier.size(21.dp))
            }
            LiquidGlassDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false },
                returnTargetKey = moreKey, ownerInline = true, songRowFluidMorph = true,
                referenceChildCards = true) {
                DropdownMenuItem(
                    text = { Text("下一首播放") },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null) },
                    enabled = unavailableReason == null,
                    executeImmediately = true,
                    onClick = onPlayNext,
                )
                DropdownMenuItem(
                    text = { Text("收藏到歌单") },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null) },
                    opensChildSurface = true,
                    onClick = {
                        menuOpen = false
                        onAddToPlaylist()
                    },
                )
                CatalogSongMenuItems(song = song, onDismiss = { menuOpen = false })
                SaveSongCoverMenuItem(
                    song = song,
                    onDismiss = { menuOpen = false },
                )
                OfficialTrackMenuItems(song, onDismiss = { menuOpen = false })
                if (canRemoveFromCurrent) {
                    DropdownMenuItem(
                        text = { Text("从当前歌单删除") },
                        leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onRemoveFromCurrent()
                        },
                    )
                }
            }
        }
    }
}
