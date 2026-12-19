package com.songguomusic.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.songguomusic.app.R
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.glass.GlassParameters
import kotlin.math.roundToInt

private val LocalQueueTextColor = staticCompositionLocalOf { Color(0xFFF6F1E6) }
private val CreamText: Color
    @Composable get() = if (LocalPlaybackGlassOptics.current) MaterialTheme.colorScheme.onSurface else LocalQueueTextColor.current
private val QueueSongRowHeight = 68.dp
private const val AnchoredQueueVisibleRows = 5
private val AnchoredQueueHeaderVerticalPadding = 8.dp
private val AnchoredQueueBottomSpacing = 6.dp

/**
 * LazyColumn 要求每一行的 key 唯一。播放队列允许同一首歌出现多次，所以不能直接使用
 * Song.id 或 stableKey；为相同歌曲附加它在当前队列中的出现序号，既保持稳定又避免崩溃。
 */
internal fun buildQueueItemKeys(queue: List<Song>): List<String> {
    val occurrences = HashMap<String, Int>()
    return queue.map { song ->
        val stableKey = song.platformRowKey()
        val occurrence = occurrences[stableKey] ?: 0
        occurrences[stableKey] = occurrence + 1
        "$occurrence:$stableKey"
    }
}

/** Only this small current-song label observes colour progress, not the LazyColumn. */
@Composable
private fun QueueTrackMetadata(
    song: Song,
    isCurrent: Boolean,
    isDragging: Boolean,
    dragStyle: QueueDragStyle,
    scrolling: Boolean,
    readabilityParameters: GlassParameters?,
    track: QueueTrackMorph?,
    modifier: Modifier,
    sharedOwner: Any?,
    emphasis: State<Float>?,
) {
    // Both endpoints retain their actual native paint; the shared renderer mixes identities.
    val focus = emphasis?.value ?: if (isCurrent) 1f else 0f
    val titleInk = when (focus) {
        0f -> CreamText.copy(alpha = .92f)
        1f -> QueueCurrentAccent
        else -> lerp(CreamText.copy(alpha = .92f), QueueCurrentAccent, focus)
    }
    val titleWeight = when (focus) {
        0f -> FontWeight.Normal
        1f -> FontWeight.Bold
        else -> FontWeight((400 + 300 * focus).roundToInt())
    }
    val artistInk = CreamText.copy(alpha = if (isDragging) dragStyle.liftedArtistAlpha else .62f)
    val metadataMayAnimate by remember(track, song.stableKey) {
        derivedStateOf { track?.targetMetadataMayAnimate(song.stableKey) != false }
    }
    val marquee = !isDragging && !scrolling && metadataMayAnimate
    // Keep a current row's marquee node through its visible contribution on return.
    CompositionLocalProvider(LocalGlassReveal provides if (track != null) null else LocalGlassReveal.current) {
    Column(modifier) {
        Text(
            text = song.title,
            modifier = Modifier.fillMaxWidth().onGloballyPositioned {
                if (sharedOwner != null) track?.reportTargetPart(sharedOwner, QueueTrackPart.TITLE, it)
            }.songMetadataMarquee(enabled = marquee),
            style = if (dragStyle == QueueDragStyle.NOW_PLAYING)
                MaterialTheme.typography.bodyLarge.withAutoGlassReadability(titleInk, readabilityParameters)
                else MaterialTheme.typography.bodyLarge,
            fontWeight = titleWeight,
            color = titleInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(Modifier.onGloballyPositioned {
            if (sharedOwner != null) track?.reportTargetPart(sharedOwner, QueueTrackPart.ARTIST, it)
        }, verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = song.displayArtist,
                style = if (dragStyle == QueueDragStyle.NOW_PLAYING)
                    MaterialTheme.typography.bodySmall.withAutoGlassReadability(artistInk, readabilityParameters)
                    else MaterialTheme.typography.bodySmall,
                color = artistInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).songMetadataMarquee(enabled = marquee),
            )
            Spacer(Modifier.width(4.dp))
            PlaybackMusicSourceMark(song, Modifier.size(14.dp).testTag("queue_song_source_icon"))
            if (song.requiresVipBadge()) {
                Spacer(Modifier.width(5.dp))
                SongVipBadge(song = song)
            }
        }
    }
    }
}

/** 播放页内嵌队列：只占歌词/封面上半区，不创建 Dialog 或 BottomSheet。 */
@Composable
fun NowPlayingQueueStage(
    queue: List<Song>,
    currentIndex: Int,
    isPlaying: Boolean,
    barColor: Color,
    favoriteKeys: Map<String, Boolean>,
    onPauseToggle: (Int) -> Unit,
    onToggleFavorite: (Song) -> Unit,
    onRemove: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    playbackControlShowsPause: Boolean = isPlaying,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(top = 12.dp),
    ) {
        QueueHeader(
            queueSize = queue.size,
            modifier = Modifier.fillMaxWidth(),
            horizontalPadding = queueHorizontalLayout(QueueDragStyle.NOW_PLAYING).contentPadding,
            trailing = {
                Icon(
                    imageVector = Icons.Filled.KeyboardArrowDown,
                    contentDescription = "关闭播放列表",
                    tint = CreamText.copy(alpha = 0.82f),
                    modifier = Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onDismiss),
                )
            },
        )
        QueueSongList(
            queue = queue,
            currentIndex = currentIndex,
            isPlaying = isPlaying,
            playbackControlShowsPause = playbackControlShowsPause,
            barColor = barColor,
            dragStyle = QueueDragStyle.NOW_PLAYING,
            favoriteKeys = favoriteKeys,
            onPauseToggle = onPauseToggle,
            onToggleFavorite = onToggleFavorite,
            onRemove = onRemove,
            onMove = onMove,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        )
    }
}

/** 主页 MiniPlayer 上方的封面取色液态玻璃播放列表卡片。 */
@Composable
internal fun AnchoredQueueCard(
    queue: List<Song>,
    currentIndex: Int,
    isPlaying: Boolean,
    barColor: Color,
    favoriteKeys: Map<String, Boolean>,
    onPauseToggle: (Int) -> Unit,
    onToggleFavorite: (Song) -> Unit,
    onRemove: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    foregroundAlpha: (() -> Float)? = null,
    referenceExpansion: ButtonGlassExpansion? = null,
    playbackControlShowsPause: Boolean = isPlaying,
) {
    val sharedTrack = LocalQueueTrackMorph.current.takeIf { referenceExpansion != null }
    val shape = RoundedCornerShape(26.dp)
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .then(if (referenceExpansion == null) Modifier.unifiedPlaybackGlassShadow(shape).clip(shape)
                else Modifier)
            .drawWithContent {
                drawContent()
                // Like a button card's source glyph, the travelling real song
                // stays native outside the newly arriving body's reveal plane.
                sharedTrack?.drawSharedTrack(this)
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
    ) {
        val compactHeaderHeight =
            30.dp + AnchoredQueueHeaderVerticalPadding * 2
        val compactLayout = queueCardLayout(
            queueSize = queue.size,
            currentIndex = currentIndex,
            maxListHeightDp = (maxHeight - compactHeaderHeight - AnchoredQueueBottomSpacing).value,
            rowHeightDp = QueueSongRowHeight.value,
            maxVisibleRows = AnchoredQueueVisibleRows,
        )
        // AppRoot supplies its external recorded body to this floating sibling; it excludes this card.
        val queueInk = if (LocalPlaybackGlassOptics.current) MaterialTheme.colorScheme.onSurface
            else playbackGlassForegroundColor(Color(0xFFF6F1E6))
        if (referenceExpansion == null) {
            PlaybackGlassBackground(shape, Modifier.matchParentSize(), barColor, readabilityForeground = queueInk,
                unifiedSurface = true)
        } else {
            ReferenceButtonCardBackground(referenceExpansion.carrierShape(),
                Modifier.matchParentSize().then(referenceExpansion.carrierModifier()), referenceExpansion)
        }
        CompositionLocalProvider(
            LocalQueueTextColor provides playbackGlassForegroundColor(Color(0xFFF6F1E6)),
        ) {
        // Glass stays in its own sibling. Keep queue rows crisp at their settled origin
        // without transient foreground magnification while the elastic glass shell unfolds,
        // and report card coordinates inside the same layer so shared-song alignment stays exact.
        Column(
            Modifier
                .fillMaxWidth()
                .then(if (referenceExpansion != null)
                    referenceExpansion.contentModifier(
                        revealContent = false,
                        preserveContentOrigin = true,
                        refractContent = false,
                    ) else
                    Modifier.glassForegroundReveal().then(
                        if (foregroundAlpha == null) Modifier else Modifier.graphicsLayer {
                            alpha = foregroundAlpha().coerceIn(0f, 1f)
                        },
                    ))
                .onGloballyPositioned { sharedTrack?.reportCard(it) },
        ) {
            QueueHeader(
                queueSize = queue.size,
                modifier = Modifier.fillMaxWidth().queueTrackReveal(sharedTrack),
                verticalPadding = AnchoredQueueHeaderVerticalPadding,
                horizontalPadding = PlaybackChromeContentAlignment.leadingDp.dp,
                horizontalEndPadding = PlaybackChromeContentAlignment.queueHeaderEndPaddingDp.dp,
                readabilityParameters = playbackGlassParameters(),
                trailing = {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowDown,
                        contentDescription = "关闭播放列表",
                        tint = CreamText.copy(alpha = 0.82f),
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onDismiss),
                    )
                },
            )
            QueueSongList(
                queue = queue,
                currentIndex = currentIndex,
                isPlaying = isPlaying,
                playbackControlShowsPause = playbackControlShowsPause,
                barColor = barColor,
                dragStyle = QueueDragStyle.PLAYBACK_BAR,
                favoriteKeys = favoriteKeys,
                onPauseToggle = onPauseToggle,
                onToggleFavorite = onToggleFavorite,
                onRemove = onRemove,
                onMove = onMove,
                sharedTrack = sharedTrack,
                compactLayout = compactLayout,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(compactLayout.listHeightDp.dp),
            )
            Spacer(Modifier.height(AnchoredQueueBottomSpacing))
        }
        }
    }
}

@Composable
private fun QueueHeader(
    queueSize: Int,
    modifier: Modifier = Modifier,
    verticalPadding: Dp = 12.dp,
    horizontalPadding: Dp = 20.dp,
    horizontalEndPadding: Dp = horizontalPadding,
    readabilityParameters: GlassParameters? = glassReadabilityParameters(),
    trailing: @Composable () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.padding(start = horizontalPadding, end = horizontalEndPadding,
            top = verticalPadding, bottom = verticalPadding),
    ) {
        Text(
            text = stringResource(R.string.queue_title) + "（$queueSize）",
            style = MaterialTheme.typography.titleMedium.withAutoGlassReadability(CreamText, readabilityParameters),
            fontWeight = FontWeight.Bold,
            color = CreamText,
            modifier = Modifier.weight(1f),
        )
        trailing()
    }
}

@Composable
private fun QueueSongList(
    queue: List<Song>,
    currentIndex: Int,
    isPlaying: Boolean,
    playbackControlShowsPause: Boolean,
    barColor: Color,
    dragStyle: QueueDragStyle,
    favoriteKeys: Map<String, Boolean>,
    onPauseToggle: (Int) -> Unit,
    onToggleFavorite: (Song) -> Unit,
    onRemove: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    modifier: Modifier = Modifier,
    sharedTrack: QueueTrackMorph? = null,
    compactLayout: QueueCardLayout? = null,
) {
    // Open at the real row on the very first measure, then follow changes in place.
    val anchor = compactLayout?.initialScrollIndex ?: queueFollowAnchor(currentIndex, queue.size)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = anchor)
    val queueItemKeys = remember(queue) { buildQueueItemKeys(queue) }
    val currentItemKey = queueItemKeys.getOrNull(currentIndex)
    val follow = if (compactLayout == null) rememberQueueFollowMotion(listState, currentItemKey, anchor) else null
    val motion = LocalSongMotion.current
    val sharedTargetToken = remember(currentItemKey, sharedTrack) { Any() }
    DisposableEffect(sharedTrack, sharedTargetToken) {
        onDispose { sharedTrack?.clearTarget(sharedTargetToken) }
    }
    val currentItemVisible by remember(listState, currentItemKey) {
        derivedStateOf { listState.layoutInfo.visibleItemsInfo.any { it.key == currentItemKey } }
    }
    val animatePlayback = shouldAnimateQueuePlayback(
        currentItemVisible = currentItemVisible,
        isPlaying = isPlaying,
        scrolling = listState.isScrollInProgress,
        motionAllowed = motion.spatialMotionEnabled,
    )
    val playbackPhase = rememberQueuePlaybackPhase(animatePlayback, currentItemKey)
    val horizontalLayout = remember(dragStyle) { queueHorizontalLayout(dragStyle) }
    val readabilityParameters = if (dragStyle == QueueDragStyle.PLAYBACK_BAR) playbackGlassParameters()
        else glassReadabilityParameters()

    if (compactLayout != null) LaunchedEffect(currentIndex, currentItemKey, compactLayout.visibleRows) {
        if (queue.isNotEmpty() && (listState.firstVisibleItemIndex != anchor || listState.firstVisibleItemScrollOffset != 0))
            listState.requestScrollToItem(anchor)
    }

    // Compact layout has its real height and no filler, so it needs no second
    // BoxWithConstraints/subcomposition during this first mounting frame.
    val drawQueue: @Composable (Dp) -> Unit = { fillerHeight ->
        if (queue.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "播放列表为空",
                    color = CreamText.copy(alpha = 0.58f),
                    modifier = Modifier.queueTrackReveal(sharedTrack),
                    style = MaterialTheme.typography.bodyMedium.withAutoGlassReadability(
                        CreamText.copy(alpha = 0.58f), readabilityParameters),
                )
            }
        } else {
        ReorderableLazyColumn(
            items = queue,
            keys = queueItemKeys,
            state = listState,
            rowHeight = QueueSongRowHeight,
            occludeContentBehindLiftedRow = dragStyle.occludesUnderlyingRows,
            liftedRowShadowElevation = dragStyle.shadowElevation,
            liftedRowHorizontalOutset = dragStyle.horizontalOutset,
            onMove = onMove,
            modifier = Modifier.fillMaxSize(),
            footer = {
                if (compactLayout == null) {
                    item(key = "queueBottomFiller") { Spacer(Modifier.height(fillerHeight)) }
                }
            },
        ) { song, index, isDragging ->
            val isCurrent = index == currentIndex
            val emphasis = if (follow != null) animateFloatAsState(
                targetValue = if (isCurrent) 1f else 0f,
                animationSpec = motion.optical(if (isCurrent) 265 else 195),
                label = "queueRowEmphasis",
            ) else null
            val dividerColor = lerp(CreamText, barColor, 0.44f).copy(alpha = 0.24f)
            val sharedDragMaterial = isDragging && LocalLiquidGlassMaterialMode.current != null
            QueueDragMaterialSurface(enabled = sharedDragMaterial, style = dragStyle) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (isDragging && !sharedDragMaterial) Modifier.queueDragSurface(dragStyle) else Modifier)
                    .drawWithContent {
                        drawContent()
                        if (index < queue.lastIndex && !isDragging) {
                            val stroke = 0.65.dp.toPx()
                            drawLine(
                                color = dividerColor.copy(alpha = dividerColor.alpha * (sharedTrack?.contentAlpha() ?: 1f)),
                                start = Offset(horizontalLayout.dividerStart.toPx(), size.height - stroke),
                                end = Offset(size.width - horizontalLayout.contentEndPadding.toPx(), size.height - stroke),
                                strokeWidth = stroke,
                                cap = StrokeCap.Round,
                            )
                        }
                    }
                    .semantics {
                        selected = isCurrent
                        if (isCurrent) stateDescription = when {
                            isPlaying -> "正在播放"
                            playbackControlShowsPause -> "等待播放，可点击暂停"
                            else -> "当前歌曲，已暂停"
                        }
                    }
                    .clickable { onPauseToggle(index) }
                    .height(QueueSongRowHeight)
                    .padding(start = horizontalLayout.contentPadding, end = horizontalLayout.contentEndPadding),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val currentTrack = sharedTrack.takeIf { index == currentIndex }
                val trackVisual = if (currentTrack != null) rememberSurfaceVisual() else null
                Row(Modifier.weight(1f)
                    .onGloballyPositioned { coordinates ->
                        if (trackVisual != null) currentTrack?.reportTarget(sharedTargetToken, song.stableKey,
                            coordinates, trackVisual)
                    }
                    .then(if (currentTrack != null && trackVisual != null)
                        Modifier.queueTrackDestination(currentTrack, song.stableKey, trackVisual)
                        else Modifier.queueTrackReveal(sharedTrack)), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.onGloballyPositioned {
                    currentTrack?.reportTargetPart(sharedTargetToken, QueueTrackPart.ARTWORK, it)
                }) {
                QueueSongArtwork(
                    uri = song.albumArtUri,
                    albumId = song.albumId,
                    isCurrent = isCurrent,
                    isPlaying = isPlaying,
                    animate = animatePlayback && !isDragging,
                    phase = { playbackPhase.value },
                    emphasis = emphasis,
                    usePreparedArtwork = currentTrack != null,
                )
                }
                Spacer(Modifier.width(12.dp))
                QueueTrackMetadata(song, isCurrent, isDragging, dragStyle, listState.isScrollInProgress,
                    readabilityParameters, currentTrack, Modifier.weight(1f), sharedTargetToken, emphasis)
                }
                val rowKey = song.platformRowKey()
                val isFavorite = favoriteKeys[rowKey]
                val favoriteFeedback = rememberFavoriteCelebration(rowKey, isFavorite)
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .queueTrackReveal(sharedTrack)
                        .clickable { favoriteFeedback.toggle(isFavorite) { onToggleFavorite(song) } },
                    contentAlignment = Alignment.Center,
                ) {
                    SoftLiquidIcon(
                        glyph = if (isFavorite == true) {
                            SoftLiquidGlyph.FAVORITE_FILLED
                        } else {
                            SoftLiquidGlyph.FAVORITE_OUTLINE
                        },
                        contentDescription = when (isFavorite) {
                            true -> "取消收藏"
                            false -> "收藏"
                            null -> stringResource(R.string.favorite_unknown)
                        },
                        tint = if (isFavorite == true) SoftLiquidActiveTint
                        else SoftLiquidPearlWhite.copy(alpha = if (isFavorite == null) .55f else .75f),
                        modifier = Modifier.size(20.dp).offset(x = horizontalLayout.actionGlyphOffset)
                            .favoriteCelebration(favoriteFeedback),
                    )
                }
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .queueTrackReveal(sharedTrack)
                        .clickable { onRemove(index) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = "从队列移除",
                        tint = CreamText.copy(alpha = 0.75f),
                        modifier = Modifier.size(20.dp).offset(x = horizontalLayout.actionGlyphOffset),
                    )
                }
            }
            }
        }
        }
    }
    val viewportModifier = modifier.onGloballyPositioned { sharedTrack?.reportViewport(it) }
    if (compactLayout != null) {
        Box(viewportModifier) { drawQueue(0.dp) }
    } else {
        val playerFollow = checkNotNull(follow)
        BoxWithConstraints(viewportModifier.then(playerFollow.viewportModifier())) {
            val reserved = maxOf(anchor, playerFollow.reservedAnchor).coerceAtMost((queue.size - 2).coerceAtLeast(0))
            drawQueue((maxHeight - QueueSongRowHeight * (queue.size - reserved)).coerceAtLeast(0.dp))
        }
    }
}
