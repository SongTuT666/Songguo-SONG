package com.songguomusic.app.ui.screens.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.CircularProgressIndicator
import com.songguomusic.app.ui.components.LocalPlaybackLight
import com.songguomusic.app.ui.motion.LocalSongMotion
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.components.SoftLiquidActiveTint
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.components.SoftLiquidPearlWhite
import com.songguomusic.app.ui.components.favoriteCelebration
import com.songguomusic.app.ui.components.rememberFavoriteCelebration
import com.songguomusic.app.ui.components.SongVipBadge
import com.songguomusic.app.ui.components.GlassDropdownMenuItem
import com.songguomusic.app.ui.components.LiquidGlassDropdownMenu
import com.songguomusic.app.ui.components.chrome.rememberSongChromeNavigationMaterial
import com.songguomusic.app.ui.components.requiresVipBadge
import com.songguomusic.app.ui.components.songMetadataMarquee
import com.songguomusic.app.ui.motion.recordSurfaceVisual
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.surfaceControlSource
import com.songguomusic.app.ui.theme.SongText as Text

/** A compact native type hierarchy leaves the record sleeve as the dominant object. */
@Composable
internal fun DailyDiscMetadata(song: Song, modifier: Modifier = Modifier) {
    val titleLineHeight = 30.sp
    val artistLineHeight = 18.sp
    val density = LocalDensity.current
    val titleSlotHeight = with(density) { titleLineHeight.toDp() }
    val artistSlotHeight = with(density) { artistLineHeight.toDp() }.coerceAtLeast(15.dp)
    // Browsing replaces the text without resizing the adjacent WebGL viewport.
    Column(modifier.fillMaxWidth().padding(horizontal = RecommendationHorizontalPadding, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = song.title,
            modifier = Modifier.fillMaxWidth().height(titleSlotHeight).wrapContentHeight(unbounded = true)
                .songMetadataMarquee().testTag("daily_shelf_selected"),
            style = MaterialTheme.typography.titleLarge.copy(
                fontFamily = FontFamily.SansSerif,
                fontSize = 24.sp,
                lineHeight = titleLineHeight,
                letterSpacing = (-.25).sp,
                fontWeight = FontWeight.Medium,
            ),
            textAlign = TextAlign.Center,
            maxLines = 1,
            minLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
        )
        Spacer(Modifier.height(9.dp))
        Row(Modifier.fillMaxWidth().height(artistSlotHeight), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center) {
            Text(
                text = song.displayArtist,
                modifier = Modifier.weight(1f, fill = false).wrapContentHeight(unbounded = true).songMetadataMarquee(),
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 13.sp,
                    lineHeight = artistLineHeight,
                    letterSpacing = .15.sp,
                    fontWeight = FontWeight.Normal,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
            )
            if (song.requiresVipBadge()) {
                Spacer(Modifier.width(7.dp))
                SongVipBadge(song)
            }
            song.dailyUnavailableReason()?.let { reason ->
                Spacer(Modifier.width(7.dp))
                Icon(Icons.Filled.Lock, reason, Modifier.size(15.dp))
            }
        }
    }
}

@Composable
internal fun DailyDiscControls(
    song: Song,
    isFavorite: Boolean?,
    isPlayingSelected: Boolean = false,
    busy: Boolean,
    playBusy: Boolean,
    favoriteBusy: Boolean,
    canStartPlayback: () -> Boolean,
    onPlay: () -> Unit,
    onTogglePlaying: () -> Unit = {},
    onToggleFavorite: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToPlaylist: () -> Unit,
    moreExpanded: Boolean,
    onMoreExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(song.stableKey) { onMoreExpandedChange(false) }
    val favoriteFeedback = rememberFavoriteCelebration(song.stableKey.takeIf { isFavorite != null }, isFavorite)
    Row(modifier.fillMaxWidth().padding(horizontal = RecommendationHorizontalPadding, vertical = 8.dp).height(60.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        DailyDiscGlassAction("daily_shelf_favorite", { favoriteFeedback.toggle(isFavorite, onToggleFavorite) },
            enabled = !busy && !favoriteBusy, pending = favoriteBusy, elasticTap = true,
            modifier = Modifier.semantics { if (favoriteBusy) stateDescription = "正在同步红心" }) {
            SoftLiquidIcon(
                glyph = if (isFavorite == true) SoftLiquidGlyph.FAVORITE_FILLED else SoftLiquidGlyph.FAVORITE_OUTLINE,
                contentDescription = when (isFavorite) {
                    true -> "取消红心"
                    false -> "添加红心"
                    null -> "读取红心状态并切换"
                },
                modifier = Modifier.size(PageHeaderMetrics.IconSize).favoriteCelebration(favoriteFeedback),
                tint = if (isFavorite == true) SoftLiquidActiveTint else SoftLiquidPearlWhite,
            )
        }
        DailyDiscPlayButton(
            state = when {
                playBusy -> DailyDiscPlayState.CONNECTING
                isPlayingSelected -> DailyDiscPlayState.PLAYING
                else -> DailyDiscPlayState.IDLE
            },
            enabled = !busy && !playBusy && (isPlayingSelected || canStartPlayback()),
            onClick = {
                if (isPlayingSelected) onTogglePlaying()
                else if (canStartPlayback()) onPlay()
            },
            modifier = Modifier.weight(1f),
        )
        Box {
            val moreKey = remember { "daily-shelf-more:${java.util.UUID.randomUUID()}" }
            val moreVisual = rememberSurfaceVisual()
            val moreGlyph = rememberSurfaceVisual()
            SideEffect { moreVisual.foreground = moreGlyph }
            DailyDiscGlassAction("daily_shelf_more", { onMoreExpandedChange(!moreExpanded) },
                glassModifier = Modifier.surfaceControlSource(moreVisual, listOf(moreKey), PageHeaderMetrics.ButtonSurfaceSize / 2)) {
                DailyDiscMoreIcon(Modifier.size(PageHeaderMetrics.IconSize).recordSurfaceVisual(moreGlyph))
            }
            LiquidGlassDropdownMenu(
                expanded = moreExpanded,
                onDismissRequest = { onMoreExpandedChange(false) },
                ownerInline = true,
                returnTargetKey = moreKey,
                paneTitle = "歌曲操作",
            ) {
                GlassDropdownMenuItem(
                    text = { Text("下一首播放") },
                    leadingIcon = {
                        SoftLiquidIcon(SoftLiquidGlyph.NEXT, modifier = Modifier.size(22.dp))
                    },
                    enabled = !busy && !playBusy && song.dailyUnavailableReason() == null,
                    executeImmediately = true,
                    onClick = {
                        onMoreExpandedChange(false)
                        onPlayNext()
                    },
                )
                GlassDropdownMenuItem(
                    text = { Text("添加到歌单") },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null, Modifier.size(22.dp)) },
                    enabled = !busy && !playBusy,
                    opensChildSurface = true,
                    onClick = {
                        onMoreExpandedChange(false)
                        onAddToPlaylist()
                    },
                )
                com.songguomusic.app.ui.components.SaveSongCoverMenuItem(
                    song = song,
                    onDismiss = { onMoreExpandedChange(false) },
                )
            }
        }
    }
}

@Composable
private fun DailyDiscMoreIcon(modifier: Modifier) {
    Box(modifier.semantics { contentDescription = "更多操作" }.drawWithCache {
        val radius = size.width * .095f
        val dots = List(3) { index ->
            val center = Offset(size.width * .5f, size.height * (.25f + .25f * index))
            center to Brush.radialGradient(
                listOf(Color.White, SoftLiquidPearlWhite, Color(0xFFA69A9F)),
                center = center - Offset(radius * .35f, radius * .45f),
                radius = radius * 1.7f,
            )
        }
        onDrawBehind {
            for ((center, brush) in dots) {
                drawCircle(brush = brush, radius = radius, center = center)
            }
        }
    })
}

/** The daily controls sample the same optical material as the Home settings capsule. */
@Composable
private fun DailyDiscGlassAction(
    tag: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    glassModifier: Modifier = Modifier,
    pending: Boolean = false,
    elasticTap: Boolean = false,
    content: @Composable () -> Unit,
) {
    RecommendationGlassAction(
        materialAvailable = rememberSongChromeNavigationMaterial() != null,
        enabled = enabled,
        onClick = onClick,
        tag = tag,
        modifier = modifier.size(PageHeaderMetrics.TouchSize),
        elasticTap = elasticTap,
        glassModifier = Modifier.shadow(6.dp, CircleShape, clip = false,
            ambientColor = Color.Black.copy(alpha = .22f), spotColor = Color.Black.copy(alpha = .22f))
            .then(glassModifier),
    ) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (enabled || pending) 1f else .42f },
            contentAlignment = Alignment.Center) { content() }
    }
}

private enum class DailyDiscPlayState { IDLE, CONNECTING, PLAYING }

@Composable
private fun DailyDiscPlayButton(
    state: DailyDiscPlayState,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val shape = RoundedCornerShape(50)
    val motion = LocalSongMotion.current
    val accent = LocalPlaybackLight.current
    val playing = state == DailyDiscPlayState.PLAYING
    val connecting = state == DailyDiscPlayState.CONNECTING

    // Q-elastic spring pop whenever the pill transitions between idle / connecting / playing.
    val popScale = remember { Animatable(1f) }
    LaunchedEffect(state) {
        if (!motion.animationsEnabled || !motion.spatialMotionEnabled) {
            popScale.snapTo(1f)
            return@LaunchedEffect
        }
        val targetPeak = if (playing) 1.06f else 0.965f
        popScale.animateTo(targetPeak, animationSpec = tween(durationMillis = 105))
        popScale.animateTo(1f, animationSpec = spring(dampingRatio = 0.46f, stiffness = 460f))
    }

    val activeFill by animateColorAsState(
        targetValue = if (playing) accent.copy(alpha = 0.24f) else Color.Transparent,
        animationSpec = motion.optical(240),
        label = "dailyShelfPlayFill",
    )
    val activeBorder by animateColorAsState(
        targetValue = if (playing) Color.White.copy(alpha = 0.34f) else Color.Transparent,
        animationSpec = motion.optical(240),
        label = "dailyShelfPlayBorder",
    )

    RecommendationGlassAction(
        materialAvailable = rememberSongChromeNavigationMaterial() != null,
        enabled = enabled,
        onClick = onClick,
        tag = "daily_shelf_play",
        elasticTap = true,
        modifier = modifier
            .height(PageHeaderMetrics.TouchSize)
            .graphicsLayer {
                scaleX = popScale.value
                scaleY = popScale.value
            }
            .semantics {
                stateDescription = when (state) {
                    DailyDiscPlayState.PLAYING -> "播放中"
                    DailyDiscPlayState.CONNECTING -> "正在连接"
                    DailyDiscPlayState.IDLE -> "播放这首"
                }
            },
        glassModifier = Modifier
            .shadow(
                elevation = if (playing) 10.dp else 6.dp,
                shape = shape,
                clip = false,
                ambientColor = if (playing) accent.copy(alpha = 0.36f) else Color.Black.copy(alpha = .22f),
                spotColor = if (playing) accent.copy(alpha = 0.36f) else Color.Black.copy(alpha = .22f),
            )
            .clip(shape)
            .background(activeFill)
            .border(1.dp, activeBorder, shape),
    ) {
        AnimatedContent(
            targetState = state,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = if (enabled || connecting) 1f else .55f },
            transitionSpec = {
                val enter = fadeIn(motion.optical(170)) +
                    scaleIn(motion.spatialSpring(.56f, 520f), initialScale = 0.84f) +
                    slideInVertically(motion.spatialSpring(.62f, 500f)) { it / 4 }
                val exit = fadeOut(motion.optical(110)) +
                    scaleOut(motion.optical(130), targetScale = 0.88f) +
                    slideOutVertically(motion.optical(120)) { -it / 4 }
                enter togetherWith exit
            },
            contentAlignment = Alignment.Center,
            label = "dailyShelfPlayState",
        ) { current ->
            Row(
                Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when (current) {
                    DailyDiscPlayState.IDLE -> {
                        SoftLiquidIcon(
                            glyph = SoftLiquidGlyph.PLAY,
                            tint = SoftLiquidPearlWhite,
                            modifier = Modifier.size(PageHeaderMetrics.IconSize),
                        )
                    }
                    DailyDiscPlayState.CONNECTING -> {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = SoftLiquidPearlWhite,
                            trackColor = SoftLiquidPearlWhite.copy(alpha = 0.22f),
                            strokeWidth = 2.dp,
                        )
                    }
                    DailyDiscPlayState.PLAYING -> {
                        SongPlayingWaveIndicator(
                            color = SoftLiquidPearlWhite,
                            animate = motion.animationsEnabled &&
                                com.songguomusic.app.ui.motion.LocalDecorativeMotionAllowed.current,
                            modifier = Modifier.size(width = 20.dp, height = 18.dp),
                        )
                    }
                }
                Spacer(Modifier.width(PageHeaderMetrics.ButtonContentGap))
                Text(
                    text = when (current) {
                        DailyDiscPlayState.IDLE -> "播放这首"
                        DailyDiscPlayState.CONNECTING -> "正在连接"
                        DailyDiscPlayState.PLAYING -> "播放中"
                    },
                    color = SoftLiquidPearlWhite,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = PageHeaderMetrics.ButtonLabelSize,
                        lineHeight = PageHeaderMetrics.ButtonLabelLineHeight,
                        letterSpacing = .25.sp,
                    ),
                    maxLines = 1,
                )
            }
        }
    }
}
