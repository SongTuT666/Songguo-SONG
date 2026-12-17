package com.songguomusic.app.ui.screens.home

import androidx.lifecycle.compose.currentStateAsState

import android.net.Uri
import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.carousel.CarouselDefaults
import androidx.compose.material3.carousel.HorizontalMultiBrowseCarousel
import androidx.compose.material3.carousel.rememberCarouselState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.remote.NeteaseRecommendedPlaylist
import com.songguomusic.app.ui.components.ArtworkImage
import com.songguomusic.app.ui.components.ClearGlassInk
import com.songguomusic.app.ui.components.ClearGlassSecondaryInk
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.clearLiquidGlass
import com.songguomusic.app.ui.components.songMetadataMarquee
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.motion.LocalDecorativeMotionAllowed
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.rootPagerAwareClickable
import com.songguomusic.app.ui.motion.surfaceReturnTarget
import com.songguomusic.app.ui.theme.SongText as Text
import kotlinx.coroutines.flow.distinctUntilChanged

private val CoverShape = RoundedCornerShape(14.dp)
internal const val MoreRecommendationsCardSourceKey = "home_more_recommendations_card"
internal const val RadarPlaylistsCardSourceKey = "home_radar_playlists_card"

internal data class HomePlaylistShelfMeta(
    val title: String = "专属歌单",
    val defaultSubtitle: String = "网易云推荐",
    val cardTestTag: String = "home_more_recommendations_card",
    val titleTestTag: String = "home_more_recommendations_title",
    val shelfTestTag: String = "home_more_recommendations_shelf",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeMoreRecommendationsCard(
    playlists: List<NeteaseRecommendedPlaylist>,
    modifier: Modifier = Modifier,
    marqueeAllowed: Boolean,
    meta: HomePlaylistShelfMeta = HomePlaylistShelfMeta(),
    sourceKey: String? = null,
    refreshing: Boolean = false,
    onRefresh: (() -> Unit)? = null,
    onArtworkSettled: (Uri?) -> Unit,
    onOpenPlaylistAt: (Int) -> Unit,
) {
    if (playlists.isEmpty()) return
    val haptics = LocalHapticFeedback.current
    val view = LocalView.current
    val glassShape = RoundedCornerShape(24.dp)
    val carousel = rememberCarouselState { playlists.size }
    val batchKey = remember(playlists) { playlists.joinToString(",") { it.id.toString() } }
    var activeIndex by remember(playlists.size) { mutableIntStateOf(0) }

    LaunchedEffect(batchKey) {
        if (activeIndex != 0) activeIndex = 0
        if (playlists.size > 1 && carousel.currentItem != 0) {
            runCatching { carousel.scrollToItem(0) }
        }
    }

    LaunchedEffect(carousel, playlists.size) {
        snapshotFlow { carousel.currentItem.coerceIn(0, (playlists.size - 1).coerceAtLeast(0)) }
            .distinctUntilChanged()
            .collect { idx ->
                val changed = activeIndex != idx
                activeIndex = idx
                if (changed) {
                    if (!view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                }
            }
    }

    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = PageCardMetrics.HorizontalPadding)
            .then(sourceKey?.let { Modifier.surfaceReturnTarget(it, cornerRadius = 24.dp) } ?: Modifier)
            .testTag(meta.cardTestTag)
            .clearLiquidGlass(glassShape, role = GlassRenderRole.CONTENT)
            .clip(glassShape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        HomePlaylistShelfHeader(
            meta = meta,
            activeIndex = activeIndex,
            totalCount = playlists.size,
            refreshing = refreshing,
            onRefresh = onRefresh,
            onOpenCurrent = { onOpenPlaylistAt(activeIndex.coerceIn(0, playlists.lastIndex)) },
        )

        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .clipToBounds()
                .testTag(meta.shelfTestTag),
        ) {
            val preferredCoverWidth = maxWidth * .55f
            if (playlists.size == 1) {
                RecommendedPlaylistCover(
                    playlist = playlists.first(),
                    defaultSubtitle = meta.defaultSubtitle,
                    index = 0,
                    modifier = Modifier
                        .width(preferredCoverWidth)
                        .aspectRatio(1f)
                        .clip(CoverShape),
                    expanded = { true },
                    visibleFraction = { 1f },
                    marqueeAllowed = marqueeAllowed,
                    onArtworkSettled = onArtworkSettled,
                    onOpen = { onOpenPlaylistAt(0) },
                )
            } else {
                val containHorizontal = remember {
                    object : NestedScrollConnection {
                        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) =
                            Offset(available.x, 0f)

                        override suspend fun onPostFling(consumed: Velocity, available: Velocity) =
                            Velocity(available.x, 0f)
                    }
                }
                HorizontalMultiBrowseCarousel(
                    state = carousel,
                    preferredItemWidth = preferredCoverWidth,
                    itemSpacing = 4.dp,
                    flingBehavior = CarouselDefaults.singleAdvanceFlingBehavior(carousel),
                    modifier = Modifier
                        .fillMaxWidth()
                        .nestedScroll(containHorizontal),
                ) { index ->
                    val playlist = playlists.getOrNull(index) ?: return@HorizontalMultiBrowseCarousel
                    key(playlist.id) {
                        val drawInfo = carouselItemDrawInfo
                        val expanded by remember(carousel, drawInfo) {
                            derivedStateOf {
                                !carousel.isScrollInProgress && drawInfo.size >= drawInfo.maxSize - 1f
                            }
                        }
                        RecommendedPlaylistCover(
                            playlist = playlist,
                            defaultSubtitle = meta.defaultSubtitle,
                            index = index,
                            modifier = Modifier
                                .aspectRatio(1f)
                                .maskClip(CoverShape),
                            expanded = { expanded },
                            visibleFraction = { drawInfo.size / drawInfo.maxSize.coerceAtLeast(1f) },
                            marqueeAllowed = marqueeAllowed,
                            onArtworkSettled = onArtworkSettled,
                            onOpen = { onOpenPlaylistAt(index) },
                        )
                    }
                }
            }
        }

        if (playlists.size > 1) {
            HomePlaylistShelfDots(
                activeIndex = activeIndex,
                totalCount = playlists.size,
            )
        }
    }
}

@Composable
private fun HomePlaylistShelfHeader(
    meta: HomePlaylistShelfMeta,
    activeIndex: Int,
    totalCount: Int,
    refreshing: Boolean,
    onRefresh: (() -> Unit)?,
    onOpenCurrent: () -> Unit,
) {
    val motion = LocalSongMotion.current
    val haptics = LocalHapticFeedback.current
    val view = LocalView.current
    val refreshSpin = remember { Animatable(0f) }
    val lifecycleState by androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val windowFocused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    val decorativeMotionAllowed = com.songguomusic.app.ui.motion.LocalDecorativeMotionAllowed.current
    val spinAllowed = motion.animationsEnabled &&
        decorativeMotionAllowed &&
        windowFocused &&
        lifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)

    LaunchedEffect(refreshing, spinAllowed) {
        if (!spinAllowed) {
            refreshSpin.snapTo(0f)
            return@LaunchedEffect
        }
        if (refreshing) {
            while (true) {
                refreshSpin.animateTo(
                    targetValue = refreshSpin.value + 360f,
                    animationSpec = tween(
                        durationMillis = motion.durationMillis(760).coerceAtLeast(1),
                        easing = LinearEasing,
                    ),
                )
            }
        } else {
            val current = refreshSpin.value % 360f
            if (current > 0.5f) {
                refreshSpin.snapTo(current)
                refreshSpin.animateTo(
                    targetValue = 360f,
                    animationSpec = motion.spatialSpring(dampingRatio = 0.78f, stiffness = 360f),
                )
            }
            refreshSpin.snapTo(0f)
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.weight(1f),
        ) {
            Text(
                meta.title,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .rootPagerAwareClickable(role = Role.Button, onClick = onOpenCurrent)
                    .testTag(meta.titleTestTag)
                    .semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = ClearGlassInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (onRefresh != null) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.14f))
                        .border(0.6.dp, Color.White.copy(alpha = 0.24f), CircleShape)
                        .testTag("${meta.cardTestTag}_refresh")
                        .rootPagerAwareClickable(role = Role.Button) {
                            if (!refreshing) {
                                if (!view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                onRefresh()
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "刷新${meta.title}",
                        tint = ClearGlassInk.copy(alpha = 0.88f),
                        modifier = Modifier
                            .size(13.dp)
                            .graphicsLayer { rotationZ = refreshSpin.value },
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .height(22.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.14f))
                .border(0.6.dp, Color.White.copy(alpha = 0.24f), CircleShape)
                .rootPagerAwareClickable(role = Role.Button, onClick = onOpenCurrent)
                .padding(start = 9.dp, end = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                "${activeIndex + 1}/$totalCount",
                style = MaterialTheme.typography.labelSmall,
                color = ClearGlassSecondaryInk,
            )
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = "查看全部${meta.title}",
                tint = ClearGlassSecondaryInk,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

@Composable
private fun HomePlaylistShelfDots(
    activeIndex: Int,
    totalCount: Int,
) {
    val motion = LocalSongMotion.current
    val maxDots = totalCount.coerceAtMost(8)
    val windowStart = when {
        totalCount <= maxDots -> 0
        activeIndex <= maxDots / 2 -> 0
        activeIndex >= totalCount - (maxDots - maxDots / 2) -> totalCount - maxDots
        else -> activeIndex - maxDots / 2
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (slot in 0 until maxDots) {
            val itemIdx = windowStart + slot
            val selected = itemIdx == activeIndex
            val dotWidth by animateDpAsState(
                targetValue = if (selected) 18.dp else 5.dp,
                animationSpec = motion.spatialSpring(dampingRatio = 0.65f, stiffness = 520f),
                label = "moreRecDotWidth",
            )
            val dotColor by animateColorAsState(
                targetValue = if (selected) ClearGlassInk.copy(alpha = 0.88f) else ClearGlassInk.copy(alpha = 0.28f),
                animationSpec = motion.color(),
                label = "moreRecDotColor",
            )
            Box(
                Modifier
                    .width(dotWidth)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
        }
    }
}

@Composable
private fun RecommendedPlaylistCover(
    playlist: NeteaseRecommendedPlaylist,
    defaultSubtitle: String,
    index: Int,
    modifier: Modifier,
    expanded: () -> Boolean,
    visibleFraction: () -> Float,
    marqueeAllowed: Boolean,
    onArtworkSettled: (Uri?) -> Unit,
    onOpen: () -> Unit,
) {
    val coverUri = remember(playlist.coverUrl) {
        playlist.coverUrl.takeIf(String::isNotBlank)?.let(Uri::parse)
    }
    val subtitle = remember(playlist.playCount, playlist.trackCount, playlist.copywriter, defaultSubtitle) {
        buildList {
            if (playlist.playCount > 0L) add(formatRecommendedPlayCount(playlist.playCount))
            if (playlist.trackCount > 0) add("${playlist.trackCount} 首")
        }.joinToString(" · ").ifBlank { playlist.copywriter.ifBlank { defaultSubtitle } }
    }
    val captionShade = remember {
        Brush.verticalGradient(
            0f to Color.Transparent,
            .46f to Color.Black.copy(alpha = .50f),
            1f to Color.Black.copy(alpha = .80f),
        )
    }
    Box(
        modifier
            .testTag("home_more_rec_cover_$index")
            .semantics {
                contentDescription = "${playlist.name}，$subtitle"
                stateDescription = if (expanded()) "已展开" else "预览"
            }
            .rootPagerAwareClickable(role = Role.Button, onClick = onOpen),
    ) {
        // Continuous scroll-driven optical parallax & subtle focus brightness — zero abrupt snap/bounce.
        ArtworkImage(
            uri = coverUri,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val focus = ((visibleFraction() - 0.35f) / 0.65f).coerceIn(0f, 1f)
                    val s = 1.04f - 0.04f * focus
                    scaleX = s
                    scaleY = s
                },
            cornerRadius = 0.dp,
            fallbackSeed = "rec_playlist:${playlist.id}",
            onLoadSettled = { onArtworkSettled(coverUri) },
        )
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val focus = ((visibleFraction() - 0.45f) / 0.55f).coerceIn(0f, 1f)
                    alpha = (1f - focus) * 0.18f
                }
                .background(Color.Black),
        )
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .clearAndSetSemantics { }
                .graphicsLayer {
                    val reveal = ((visibleFraction() - .72f) / .28f).coerceIn(0f, 1f)
                    alpha = reveal
                    translationY = (1f - reveal) * 8.dp.toPx()
                }
                .background(captionShade)
                .padding(start = 11.dp, end = 11.dp, top = 22.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                playlist.name,
                modifier = Modifier.recentTitleMarquee(enabled = marqueeAllowed && expanded()),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = Color.White,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                subtitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = Color.White.copy(alpha = .84f),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

internal fun formatRecommendedPlayCount(count: Long): String = when {
    count >= 100_000_000L -> String.format("%.1f亿播放", count / 100_000_000.0)
    count >= 10_000L -> "${count / 10_000L}万播放"
    count > 0L -> "${count}次播放"
    else -> ""
}

@Composable
private fun Modifier.recentTitleMarquee(enabled: Boolean): Modifier {
    if (!enabled || !LocalSongMotion.current.spatialMotionEnabled || !LocalDecorativeMotionAllowed.current) return this
    var visible by remember { mutableStateOf(false) }
    val updateVisibility: (LayoutCoordinates) -> Unit = remember {
        { coordinates ->
            // Observe the title viewport after ancestor placement and scroll clipping.
            val inViewport = coordinates.isAttached && !coordinates.boundsInWindow().isEmpty
            if (visible != inViewport) visible = inViewport
        }
    }
    return onGloballyPositioned(updateVisibility).songMetadataMarquee(enabled = visible)
}
