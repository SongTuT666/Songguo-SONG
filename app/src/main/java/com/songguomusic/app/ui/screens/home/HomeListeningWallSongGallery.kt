package com.songguomusic.app.ui.screens.home

import android.net.Uri
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.player.listening.TrackIdentity
import androidx.compose.ui.util.lerp
import com.songguomusic.app.R
import com.songguomusic.app.data.musicarchive.MusicArchiveTrack
import com.songguomusic.app.data.musicarchive.MusicArchiveTrackReference
import com.songguomusic.app.ui.components.ArtworkImage
import com.songguomusic.app.ui.components.GlassIconButton
import com.songguomusic.app.ui.components.GlassPressKind
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.components.rememberGlassIconIndication
import com.songguomusic.app.ui.components.songMetadataMarquee
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.rootPagerAwareClickable
import com.songguomusic.app.ui.theme.SongText as Text
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToInt

private const val WallSongColumns = 6
private const val WallSongStackMinCount = 4
private val WallSongTileHeight = 51.dp
private val WallSongExpandedWidth = 138.dp
private val WallSongExpandedHeight = 84.dp
private val WallSongGridGap = 3.dp
private val WallSongCompactShape = RoundedCornerShape(7.dp)
private val WallSongExpandedShape = RoundedCornerShape(12.dp)
private val WallSongTransportGlyphSize = 22.dp
private val WallSongPlayGlyphEndOffset = 13.dp
private val WallSongNextGlyphEndOffset = 2.dp

private data class WallGallerySong(
    val reference: MusicArchiveTrackReference,
    val identity: TrackIdentity,
    val eventCount: Int,
) {
    // The representative listening event can change when this same song is heard again.
    val key: String = "${reference.accountScopeKey.length}:${reference.accountScopeKey}${reference.trackKey}"
}

private class WallSongFocusMotion(
    private val previous: Map<String, Float> = emptyMap(),
    val target: String? = null,
) {
    val progress = Animatable(0f)
    private val settled = target?.let { mapOf(it to 1f) }.orEmpty()

    fun weight(key: String): Float {
        val from = previous[key] ?: 0f
        val to = if (key == target) 1f else 0f
        return if (from == to) from else lerp(from, to, progress.value.coerceIn(0f, 1f))
    }

    fun snapshot(): Map<String, Float> {
        val fraction = progress.value.coerceIn(0f, 1f)
        if (fraction == 0f) return previous
        if (fraction == 1f) return settled
        return buildMap {
            for ((key, from) in previous) {
                val to = if (key == target) 1f else 0f
                val weight = if (from == to) from else lerp(from, to, fraction)
                if (weight > 0f) put(key, weight)
            }
            if (target != null && target !in previous) put(target, fraction)
        }
    }
}

@Composable
internal fun HomeListeningWallSongGallery(
    date: LocalDate,
    tracks: List<MusicArchiveTrack>,
    active: Boolean,
    playback: HomeListeningWallViewModel,
    nextOffset: Int?,
    onLoadMore: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val motion = LocalSongMotion.current
    val songs = remember(tracks) {
        tracks.map { WallGallerySong(it.reference(), it.entry.snapshot.context.trackIdentity, it.eventCount) }
    }
    val rows = remember(songs) { songs.chunked(WallSongColumns) }
    val rowIndexBySong = remember(rows) {
        buildMap {
            rows.forEachIndexed { index, row -> row.forEach { put(it.key, index) } }
        }
    }
    val currentSongs by rememberUpdatedState(songs)
    var selectedSong by remember(date) { mutableStateOf<String?>(null) }
    var focus by remember(date) { mutableStateOf(WallSongFocusMotion()) }
    val focusWeights = remember(focus) { derivedStateOf { focus.snapshot() } }
    val listState = key(date) { rememberLazyListState() }
    val compactDecode = with(density) { 56.dp.toPx() }
    val tileIndication = rememberGlassIconIndication(GlassPressKind.Action, recordSourceAnchor = false)
    val target = selectedSong?.takeIf { id -> songs.any { it.key == id } }

    LaunchedEffect(active, date, target, motion) {
        if (!active) return@LaunchedEffect
        if (target == null) selectedSong = null
        if (focus.target != target) {
            focus = WallSongFocusMotion(focus.snapshot(), target)
        }
        if (target == null && focus.snapshot().isEmpty()) return@LaunchedEffect
        focus.progress.animateTo(1f, motion.spatialSpring(dampingRatio = .88f, stiffness = 730f))
        if (target != null) {
            withFrameNanos { }
            if (!listState.isScrollInProgress) {
                val songIndex = currentSongs.indexOfFirst { it.key == target }
                val info = listState.layoutInfo
                val row = info.visibleItemsInfo.firstOrNull { songIndex >= 0 && it.index == songIndex / WallSongColumns }
                if (row != null) {
                    val delta = when {
                        row.offset < info.viewportStartOffset ||
                            row.size > info.viewportEndOffset - info.viewportStartOffset ->
                            row.offset - info.viewportStartOffset
                        row.offset + row.size > info.viewportEndOffset -> row.offset + row.size - info.viewportEndOffset
                        else -> 0
                    }
                    if (delta != 0) listState.animateScrollBy(delta.toFloat(),
                        motion.spatialSpring(dampingRatio = .92f, stiffness = 520f))
                }
            }
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize().padding(top = 4.dp).clipToBounds()
            .testTag("home_listening_wall_day_covers"),
        userScrollEnabled = active,
        verticalArrangement = Arrangement.spacedBy(WallSongGridGap),
    ) {
        itemsIndexed(rows, key = { _, row -> row.first().key }, contentType = { _, _ -> "wall_song_row" }) { index, row ->
            val rowFocus = focus
            val geometry = remember(row.size, density) {
                with(density) {
                    WallSongRowGeometry(row.size, WallSongGridGap.roundToPx(), WallSongTileHeight.roundToPx(),
                        WallSongExpandedWidth.roundToPx(), WallSongExpandedHeight.roundToPx())
                }
            }
            val rowWeights = remember(row.size) { FloatArray(row.size) }
            val otherRowsFocus = remember(row.size, rows.size > 1) {
                if (row.size < WallSongColumns && rows.size > 1) ArrayList<WallSongRowFocus>(2) else null
            }
            Layout(
                modifier = Modifier.fillMaxWidth(),
                content = {
                    row.forEach { song ->
                        key(song.key) {
                            val expanded by remember(rowFocus, song.key) {
                                derivedStateOf { rowFocus.weight(song.key) > 0f }
                            }
                            val controlsReady by remember(rowFocus, song.key) {
                                derivedStateOf { rowFocus.weight(song.key) >= .93f }
                            }
                            val ownsInput = active && song.key == target
                            val reference = song.reference
                            Box(
                                Modifier.graphicsLayer {
                                    val amount = rowFocus.weight(song.key)
                                    shape = when (amount) {
                                        0f -> WallSongCompactShape
                                        1f -> WallSongExpandedShape
                                        else -> RoundedCornerShape(lerp(7f, 12f, amount).dp)
                                    }
                                    clip = true
                                }.testTag("home_listening_wall_song_cover"),
                            ) {
                                Box(
                                    Modifier.matchParentSize().rootPagerAwareClickable(
                                        interactionSource = null, indication = tileIndication, enabled = active,
                                        onClickLabel = if (song.key == target) "收起封面" else "展开封面",
                                        role = Role.Button,
                                    ) { selectedSong = if (song.key == target) null else song.key }
                                        .semantics {
                                            selected = song.key == target
                                            contentDescription = reference.metadata.title
                                        }.then(if (ownsInput) Modifier.testTag("home_listening_wall_song_focus_close") else Modifier),
                                ) {
                                    if (expanded) {
                                        val opening = LocalArchiveCalendarArtwork.current
                                            ?.ready(calendarArtworkKey(reference, compactDecode))
                                        val uri = remember(reference.metadata.coverUri) {
                                            reference.metadata.coverUri?.let(Uri::parse)
                                        }
                                        ArtworkImage(uri, Modifier.fillMaxSize(), cornerRadius = 0.dp,
                                            fallbackSeed = reference.trackKey, openingArtworkPainter = opening)
                                    } else {
                                        ArchiveCalendarArtwork(reference, compactDecode, Modifier.fillMaxSize())
                                    }
                                }
                                if (expanded) WallSongCoverOverlay(
                                    song = song, enabled = ownsInput && controlsReady,
                                    playback = playback,
                                    marqueeAllowed = ownsInput && controlsReady && !listState.isScrollInProgress,
                                    onPlay = { playback.playTrack(date, reference, song.identity) },
                                    onPlayNext = { playback.enqueueTrack(date, reference) },
                                    modifier = Modifier.matchParentSize().testTag("home_listening_wall_song_focus")
                                        .graphicsLayer {
                                            alpha = ((rowFocus.weight(song.key) - .66f) / .31f).coerceIn(0f, 1f)
                                        },
                                )
                            }
                        }
                    }
                },
            ) { measurables, constraints ->
                val width = constraints.maxWidth
                // A complete row observes only its own expansion. Keep all six covers in place
                // when another row opens, without remeasuring this row on each animation frame.
                row.forEachIndexed { i, song -> rowWeights[i] = rowFocus.weight(song.key) }
                otherRowsFocus?.let { neighbors ->
                    neighbors.clear()
                    for ((key, weight) in focusWeights.value) {
                        val sourceRow = rowIndexBySong[key] ?: continue
                        if (sourceRow != index) neighbors.add(WallSongRowFocus(rows[sourceRow].size, weight))
                    }
                }
                val frame = geometry.frame(width, rowWeights, otherRowsFocus.orEmpty())
                val placeables = measurables.mapIndexed { i, tile ->
                    val bounds = frame.tiles[i]
                    tile.measure(Constraints.fixed(bounds.width, bounds.height))
                }
                layout(width, frame.height) {
                    placeables.forEachIndexed { i, tile ->
                        val bounds = frame.tiles[i]
                        tile.placeRelative(bounds.left, bounds.top)
                    }
                }
            }
            if (index == rows.lastIndex && nextOffset != null && active) {
                LaunchedEffect(nextOffset) { onLoadMore(nextOffset) }
            }
        }
    }
}

internal data class WallSongRowFrame(val height: Int, val tiles: List<IntRect>)

internal data class WallSongRowFocus(val songCount: Int, val weight: Float)

/** Each lazy item keeps its endpoints and measurement scratch space until the width changes. */
internal class WallSongRowGeometry(
    private val count: Int,
    private val gap: Int,
    private val compactHeight: Int,
    private val expandedWidth: Int,
    private val expandedHeight: Int,
) {
    private var width = -1
    private var spacing = 0
    private lateinit var compact: WallSongRowFrame
    private val expandedFrames = arrayOfNulls<WallSongRowFrame>(count)
    private val smallFrames = arrayOfNulls<WallSongRowFrame>(WallSongColumns + 1)
    private val left = FloatArray(count)
    private val top = FloatArray(count)
    private val right = FloatArray(count)
    private val bottom = FloatArray(count)
    private val bounds = Array(count) { Rect.Zero }
    private val scales = FloatArray(count)

    private fun updateWidth(value: Int) {
        width = value
        spacing = gap.coerceIn(0, ((width - WallSongColumns) / (WallSongColumns - 1)).coerceAtLeast(0))
        val compactWidth = width - (WallSongColumns - 1) * spacing
        val base = compactWidth / WallSongColumns
        val remainder = compactWidth % WallSongColumns
        fun edge(index: Int): Int = index * base + minOf(index, remainder)
        compact = WallSongRowFrame(compactHeight, List(count) { index ->
            val offset = index * spacing
            IntRect(edge(index) + offset, 0, edge(index + 1) + offset, compactHeight)
        })
        expandedFrames.fill(null)
        smallFrames.fill(null)
    }

    private fun expanded(selected: Int): WallSongRowFrame =
        expandedFrames[selected] ?: buildExpanded(selected).also { expandedFrames[selected] = it }

    private fun buildExpanded(selected: Int): WallSongRowFrame {
        val coverWidth = minOf(expandedWidth, width / 2)
        if (count == 1) return WallSongRowFrame(expandedHeight, listOf(IntRect(0, 0, coverWidth, expandedHeight)))
        val stacked = count >= WallSongStackMinCount
        val gapDivisor = if (stacked) WallSongColumns - 2 else count - 1
        val tileGap = minOf(spacing, ((width - coverWidth) / gapDivisor - 1).coerceAtLeast(0))
        val neighborHeight = wallSongNeighborHeight(width, tileGap, expandedWidth, expandedHeight, count)
        val square = (neighborHeight - tileGap) / 2
        val tileHeight = if (stacked) 2 * square + tileGap else neighborHeight
        val result = compact.tiles.toMutableList()
        var x = 0
        fun place(index: Int, top: Int, width: Int, bottom: Int) {
            result[index] = IntRect(x, top, x + width, bottom)
        }
        fun single(index: Int) {
            place(index, 0, tileHeight, tileHeight)
            x += tileHeight + tileGap
        }
        fun stack(first: Int, end: Int) {
            place(first, 0, square, square)
            if (first + 1 < end) place(first + 1, square + tileGap, square, tileHeight)
            x += square + tileGap
        }

        val firstRight = selected + 1
        val rightCount = count - firstRight
        val leftSingles = if (stacked) selected % 2 else selected
        // A short row packs complete pairs first and can leave an upper tile at the right edge.
        val rightSingles = when {
            !stacked -> rightCount
            count == WallSongColumns -> rightCount % 2
            else -> 0
        }
        val rightStackEnd = count - rightSingles
        for (index in 0 until leftSingles) single(index)
        for (index in leftSingles until selected step 2) stack(index, selected)
        place(selected, 0, coverWidth, expandedHeight)
        x += coverWidth + tileGap
        for (index in firstRight until rightStackEnd step 2) stack(index, rightStackEnd)
        for (index in rightStackEnd until count) single(index)
        return WallSongRowFrame(expandedHeight, result)
    }

    private fun small(sourceCount: Int): WallSongRowFrame {
        smallFrames.getOrNull(sourceCount)?.let { return it }
        // Match the expanded row's small squares.
        val outsideHeight = wallSongNeighborHeight(width, spacing, expandedWidth, expandedHeight, sourceCount)
        val side = minOf((outsideHeight - spacing) / 2, (width - (count - 1) * spacing) / count).coerceAtLeast(1)
        return WallSongRowFrame(side, List(count) { index ->
            val x = index * (side + spacing)
            IntRect(x, 0, x + side, side)
        }).also { if (sourceCount in smallFrames.indices) smallFrames[sourceCount] = it }
    }

    private fun blend(frame: WallSongRowFrame, amount: Float) {
        for (index in 0 until count) {
            val tile = frame.tiles[index]
            left[index] += amount * tile.left
            top[index] += amount * tile.top
            right[index] += amount * tile.right
            bottom[index] += amount * tile.bottom
        }
    }

    fun frame(value: Int, focus: FloatArray, otherRowsFocus: List<WallSongRowFocus>): WallSongRowFrame {
        if (width != value) updateWidth(value)
        val localAmount = focus.sum()
        val neighbors = if (count == WallSongColumns) emptyList() else otherRowsFocus
        val total = localAmount + neighbors.sumOf { it.weight.toDouble() }.toFloat()
        if (count == 0 || total <= 0f || width < count * (spacing + 2)) return compact

        val fullyFocused = focus.indexOfFirst { it == 1f }
        if (fullyFocused >= 0) return expanded(fullyFocused)
        if (localAmount == 0f && neighbors.size == 1 && neighbors[0].weight == 1f) {
            return small(neighbors[0].songCount)
        }
        val divisor = total.coerceAtLeast(1f)
        val compactAmount = 1f - total.coerceAtMost(1f)
        for (index in 0 until count) {
            val tile = compact.tiles[index]
            left[index] = tile.left * compactAmount
            top[index] = tile.top * compactAmount
            right[index] = tile.right * compactAmount
            bottom[index] = tile.bottom * compactAmount
        }
        var height = compactHeight * compactAmount
        focus.forEachIndexed { index, weight ->
            if (weight > 0f) {
                val target = expanded(index)
                val amount = weight / divisor
                blend(target, amount)
                height += amount * target.height
            }
        }
        for (outside in neighbors) {
            if (outside.weight > 0f) {
                val target = small(outside.songCount)
                val amount = outside.weight / divisor
                blend(target, amount)
                height += amount * target.height
            }
        }
        // Covers that change from side by side to stacked give each other room to pass.
        for (index in 0 until count) bounds[index] = Rect(left[index], top[index], right[index], bottom[index])
        scales.fill(1f)
        for (i in 0 until count) for (j in i + 1 until count) {
            val fit = wallCoverSeparation(bounds[i], bounds[j], spacing)
            scales[i] = minOf(scales[i], fit)
            scales[j] = minOf(scales[j], fit)
        }
        return WallSongRowFrame(height.roundToInt(), List(count) { index ->
            val rect = bounds[index]
            val inset = (1f - scales[index]) / 2f
            val insetX = rect.width * inset
            val insetY = rect.height * inset
            IntRect(
                (rect.left + insetX).roundToInt(),
                (rect.top + insetY).roundToInt(),
                (rect.right - insetX).roundToInt(),
                (rect.bottom - insetY).roundToInt(),
            )
        })
    }
}

private fun wallSongNeighborHeight(width: Int, spacing: Int, expandedWidth: Int, expandedHeight: Int, count: Int): Int {
    val neighbors = count - 1
    if (neighbors <= 0) return expandedHeight
    val available = width - minOf(expandedWidth, width / 2)
    if (count < WallSongStackMinCount) return minOf(expandedHeight, (available / neighbors - spacing).coerceAtLeast(1))
    // Share the full-size and stacked square sizes across all rows using the stacked layout.
    val heightLimit = (available / 2 - spacing).coerceAtLeast(spacing + 2)
    return minOf(expandedHeight, heightLimit)
}

private fun wallCoverSeparation(first: Rect, second: Rect, spacing: Int): Float {
    val horizontal = 2f * (abs(first.center.x - second.center.x) - spacing) / (first.width + second.width)
    val vertical = 2f * (abs(first.center.y - second.center.y) - spacing) / (first.height + second.height)
    return maxOf(horizontal, vertical).coerceIn(0f, 1f)
}

@Composable
private fun WallSongCoverOverlay(
    song: WallGallerySong,
    enabled: Boolean,
    playback: HomeListeningWallViewModel,
    marqueeAllowed: Boolean,
    onPlay: () -> Unit,
    onPlayNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val title = song.reference.metadata.title
    val artist = song.reference.metadata.artist
    val playing by remember(playback, song.identity) { playback.observeTrackShowsPause(song.identity) }
        .collectAsStateWithLifecycle(initialValue = playback.trackShowsPause(song.identity))
    var titleVisible by remember { mutableStateOf(false) }
    val count = song.eventCount.toString()
    val countSize = when (count.length) {
        1, 2 -> 12.sp
        3 -> 9.sp
        else -> 7.sp
    }
    Box(modifier.then(if (enabled) Modifier else Modifier.clearAndSetSemantics {})) {
        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(start = if (count.length == 1) 9.dp else 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.weight(1f).clearAndSetSemantics { contentDescription = "聆听 ${song.eventCount} 次" },
                horizontalArrangement = Arrangement.spacedBy(if (count.length == 1) 4.dp else 2.dp),
                verticalAlignment = Alignment.CenterVertically) {
                WallCoverHeadphones()
                WallCoverText(count, fontSize = countSize, lineHeight = 15.sp,
                    weight = FontWeight.SemiBold)
            }
            GlassIconButton(onClick = onPlay, enabled = enabled, trackSource = false, elasticTap = true,
                modifier = Modifier.size(PageHeaderMetrics.TouchSize).testTag("home_listening_wall_song_play")
                    .semantics { contentDescription = if (playing) "暂停《${title}》" else "播放《${title}》" }) {
                // Bring the visible icon pair together within two full, separate touch targets.
                HomeWallPearlIcon(if (playing) R.drawable.soft_liquid_pause else R.drawable.soft_liquid_play,
                    Modifier.offset(x = WallSongPlayGlyphEndOffset).size(WallSongTransportGlyphSize))
            }
            GlassIconButton(onClick = onPlayNext, enabled = enabled, trackSource = false, elasticTap = true,
                modifier = Modifier.size(PageHeaderMetrics.TouchSize).testTag("home_listening_wall_song_play_next")
                    .semantics { contentDescription = "下一首播放《${title}》" }) {
                HomeWallPearlIcon(R.drawable.soft_liquid_next,
                    Modifier.offset(x = WallSongNextGlyphEndOffset).size(WallSongTransportGlyphSize))
            }
        }
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 9.dp, end = 9.dp, bottom = 8.dp)) {
            // The marquee measures its text at natural width. Keep that width inside the title slot.
            Box(
                Modifier.fillMaxWidth().clipToBounds()
                    .onGloballyPositioned { coordinates ->
                        titleVisible = coordinates.isAttached && !coordinates.boundsInWindow().isEmpty
                    }
                    .testTag("home_listening_wall_song_title")
                    .clearAndSetSemantics { text = AnnotatedString(title) },
            ) {
                WallCoverText(
                    title, fontSize = 14.sp, lineHeight = 17.sp, weight = FontWeight.SemiBold,
                    modifier = Modifier.songMetadataMarquee(enabled = marqueeAllowed && titleVisible),
                )
            }
            WallCoverText(artist, fontSize = 11.sp, lineHeight = 15.sp, weight = FontWeight.Medium)
        }
    }
}

private val WallCoverInkEdge = Color.Black.copy(alpha = .82f)
private val WallCoverGlyphEdge = Color(0xA85B4B43)

@Composable
internal fun HomeWallPearlIcon(@DrawableRes drawable: Int, modifier: Modifier) {
    val painter = painterResource(drawable)
    Box(modifier.drawWithCache {
        val edge = .47.dp.toPx()
        val outline = ColorFilter.tint(WallCoverGlyphEdge)
        onDrawBehind {
            // A small edge follows the actual alpha mask over light artwork.
            val glyphSize = size
            translate(left = -edge) { with(painter) { draw(glyphSize, colorFilter = outline) } }
            translate(left = edge) { with(painter) { draw(glyphSize, colorFilter = outline) } }
            translate(top = -edge) { with(painter) { draw(glyphSize, colorFilter = outline) } }
            translate(top = edge) { with(painter) { draw(glyphSize, colorFilter = outline) } }
            with(painter) { draw(glyphSize) }
        }
    })
}

@Composable
private fun WallCoverText(
    value: String, fontSize: TextUnit, lineHeight: TextUnit, weight: FontWeight, modifier: Modifier = Modifier,
) {
    var measured by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(value, color = Color.White, fontSize = fontSize, fontWeight = weight, lineHeight = lineHeight,
        maxLines = 1, overflow = TextOverflow.Ellipsis, onTextLayout = { measured = it },
        modifier = modifier.drawWithCache {
            val stroke = Stroke(width = 1.dp.toPx(), join = StrokeJoin.Round)
            onDrawWithContent {
                measured?.let { drawText(it, color = WallCoverInkEdge, drawStyle = stroke) }
                drawContent()
            }
        })
}

@Composable
private fun WallCoverHeadphones() {
    Box(Modifier.size(17.dp).drawWithCache {
        val side = size.minDimension
        val band = Path().apply {
            moveTo(.163f * side, .64f * side)
            cubicTo(.131f * side, .33f * side, .25f * side, .139f * side, .50f * side, .139f * side)
            cubicTo(.75f * side, .139f * side, .869f * side, .33f * side, .837f * side, .64f * side)
        }
        val pads = Path().apply {
            val corner = CornerRadius(.086f * side)
            addRoundRect(RoundRect(.103f * side, .516f * side, .348f * side, .906f * side, corner))
            addRoundRect(RoundRect(.652f * side, .516f * side, .897f * side, .906f * side, corner))
        }
        val pearl = Brush.verticalGradient(
            .12f to Color(0xFFFFFDF8),
            .56f to Color(0xFFF6F1E6),
            .92f to Color(0xFFCCC2B7),
            endY = side,
        )
        val bandStroke = Stroke(width = side * .107f, cap = StrokeCap.Round)
        val bandEdge = Stroke(width = bandStroke.width + .8.dp.toPx(), cap = StrokeCap.Round)
        val padEdge = Stroke(width = .8.dp.toPx())
        onDrawBehind {
            drawPath(band, WallCoverGlyphEdge, style = bandEdge)
            drawPath(pads, WallCoverGlyphEdge, style = padEdge)
            drawPath(band, pearl, style = bandStroke)
            drawPath(pads, pearl)
        }
    })
}


