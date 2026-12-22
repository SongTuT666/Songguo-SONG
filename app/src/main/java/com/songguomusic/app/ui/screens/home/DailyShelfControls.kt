package com.songguomusic.app.ui.screens.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.matchesPlatformTrack
import com.songguomusic.app.data.remote.isPlaceholderLyricLine
import com.songguomusic.app.lyrics.LrcParser
import com.songguomusic.app.lyrics.LyricTimeline
import com.songguomusic.app.lyrics.SmoothLyricClock
import com.songguomusic.app.lyrics.WordTimedLyricText
import com.songguomusic.app.lyrics.drawableLyricWords
import com.songguomusic.app.lyrics.lyricInkCues
import com.songguomusic.app.player.MutableLyricPlaybackClockSample
import com.songguomusic.app.player.isSystemLyricCreditOrNoticeLine
import com.songguomusic.app.player.isValidSystemTranslation
import com.songguomusic.app.ui.components.SoftLiquidPearlWhite
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.theme.SongText as Text
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val DailyShelfListHintHeight = 48.dp

/** One entry per lead phrase. Only the playing card has a lyric clock. */
internal class PaperLyrics private constructor(val lines: List<LyricLine>, val timeline: LyricTimeline) {
    fun indexAt(time: Long): Int {
        val state = timeline.at(time)
        return (state.voiceIndex ?: state.focusIndex).coerceIn(lines.indices)
    }

    companion object {
        // Additional arrangement credits found at the start of recommendation tracks.
        private val personnel = Regex(
            """^\s*(?:指挥(?:家)?|乐团|管弦乐(?:团)?|录音室|合声|配器|制作统筹|出版|Conductor|Orchestra|Orchestration)\s*[:：]""",
            RegexOption.IGNORE_CASE,
        )

        fun from(document: LyricDocument): PaperLyrics? {
            val lines = document.lines.filter {
                !it.isBackground && it.text.isNotBlank() && it.text.trim() != "//" &&
                    !LrcParser.isLyricCreditLine(it.text) && !personnel.containsMatchIn(it.text) &&
                    !isPlaceholderLyricLine(it.text) && !isSystemLyricCreditOrNoticeLine(it.text)
            }
            if (lines.isEmpty()) return null
            return PaperLyrics(lines, LyricTimeline(document.copy(lines = lines)))
        }
    }
}

internal fun paperLyricKey(song: Song, currentSong: Song?, isPlaying: Boolean): String? =
    currentSong?.takeIf { isPlaying && it.matchesPlatformTrack(song) }?.stableKey

internal fun resolvePaperLyricSubtitle(
    line: LyricLine,
    mode: com.songguomusic.app.data.model.LyricSubtitleMode,
): String? {
    val trans = line.translation?.takeIf { isValidSystemTranslation(line.text, it) }?.trim()?.takeIf(String::isNotBlank)
    val roma = line.romanization?.trim()?.takeIf { it.isNotBlank() && !it.equals(line.text, ignoreCase = true) }
    return when (mode) {
        com.songguomusic.app.data.model.LyricSubtitleMode.TRANSLATION -> trans ?: roma
        com.songguomusic.app.data.model.LyricSubtitleMode.ROMANIZATION -> roma ?: trans
        com.songguomusic.app.data.model.LyricSubtitleMode.BOTH -> when {
            roma != null && trans != null && !roma.equals(trans, ignoreCase = true) -> "$roma · $trans"
            else -> trans ?: roma
        }
    }
}

@Composable
private fun PaperCaptionOrnament() {
    Canvas(Modifier.size(72.dp, 6.dp)) {
        val gold = Color(0xFFFFE9BB)
        val x = center.x
        val y = center.y
        val gap = 7.dp.toPx()
        val hair = .65.dp.toPx()
        val light = gold.copy(alpha = .65f)
        drawLine(Brush.horizontalGradient(listOf(Color.Transparent, light), 0f, x-gap),
            Offset(0f,y), Offset(x-gap,y), hair)
        drawLine(Brush.horizontalGradient(listOf(light,Color.Transparent), x+gap, size.width),
            Offset(x+gap,y), Offset(size.width,y), hair)
        drawPath(Path().apply {
            moveTo(x,y*.12f); lineTo(x+y,y); lineTo(x,y*1.88f); lineTo(x-y,y); close()
        }, gold.copy(alpha = .87f))
    }
}

@Composable
internal fun DailyPaperCaption(
    song: Song, viewModel: DailyRecommendationViewModel, owner: String, currentSong: Song?,
    isPlaying: Boolean, ready: Boolean, entering: Boolean, modifier: Modifier,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val motion = LocalSongMotion.current
    val currentKey = paperLyricKey(song, currentSong, isPlaying)
    var score by remember(owner, song.stableKey) { mutableStateOf<PaperLyrics?>(null) }
    var comment by remember(owner, song.stableKey, currentKey) { mutableStateOf<PaperComment?>(null) }
    val arrival = remember(owner, song.stableKey, currentKey) { Animatable(0f) }
    fun hasCaption() = if (currentKey != null) score != null else comment != null
    val hasContent = hasCaption()
    val canRead = if (currentKey == null) entering else ready
    LaunchedEffect(owner, song.stableKey, currentKey, canRead, lifecycle) {
        if (!canRead || hasContent) return@LaunchedEffect
        if (currentKey == null) {
            // A warm quote can join the very first page transition, before NavHost resumes.
            viewModel.cachedPaperComment(song, owner)?.let {
                arrival.snapTo(1f)
                comment = it
                return@LaunchedEffect
            }
        }
        val active = if (currentKey == null) Lifecycle.State.STARTED else Lifecycle.State.RESUMED
        lifecycle.repeatOnLifecycle(active) {
            if (hasCaption()) return@repeatOnLifecycle
            try {
                if (currentKey == null) {
                    // Draw once per selection, never in composition or while passing through a card.
                    comment = viewModel.paperComment(song, owner)
                } else {
                    score = withContext(Dispatchers.Default) { viewModel.paperLyrics(song) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // An unavailable caption leaves the same space empty.
            }
        }
    }
    LaunchedEffect(arrival, hasContent) {
        if (hasContent && arrival.value < 1f) arrival.animateTo(1f, motion.optical(if (currentKey == null) 100 else 235))
    }
    val tag = if (currentKey == null) "daily_paper_comment" else "daily_paper_lyrics"
    Box(modifier.clipToBounds().testTag(tag), contentAlignment = Alignment.Center) {
        val ink = Modifier.fillMaxSize().graphicsLayer {
            alpha = arrival.value
            translationY = (1f - arrival.value) * 5.dp.toPx()
        }
        if (currentKey == null) {
            val quote = comment ?: return@Box
            val scope = rememberCoroutineScope()
            // One fixed tap target survives the whole text handoff. The viewport still owns vertical drags.
            AnimatedContent(
                targetState = quote, contentAlignment = Alignment.Center,
                modifier = ink.clickable(
                    interactionSource = null, indication = null, enabled = ready,
                    role = Role.Button, onClickLabel = "换一条热评",
                ) {
                    val next = viewModel.cachedPaperComment(song, owner)
                    if (next != null) comment = next
                    else scope.launch {
                        viewModel.paperComment(song, owner)?.let { comment = it }
                    }
                },
                transitionSpec = {
                    if (!motion.spatialMotionEnabled) {
                        return@AnimatedContent (fadeIn(motion.optical(100)) togetherWith
                            fadeOut(motion.optical(90))).using(null)
                    }
                    val enter = fadeIn(motion.optical(215, delayMillis = 55)) +
                        slideInVertically(motion.response(345, delayMillis = 30)) { it / 7 }
                    val exit = fadeOut(motion.optical(130)) +
                        slideOutVertically(motion.optical(165)) { -it / 9 }
                    (enter togetherWith exit).using(null)
                },
                label = "paperComment",
            ) { item ->
                PaperVerse("“${item.text}”", item.author.takeIf { it.isNotBlank() }?.let { "— $it" })
            }
            return@Box
        }
        val page = score ?: return@Box
        val translation by viewModel.showPaperTranslation.collectAsStateWithLifecycle(initialValue = true)
        val subtitleMode by viewModel.paperSubtitleMode.collectAsStateWithLifecycle(
            initialValue = com.songguomusic.app.data.model.LyricSubtitleMode.TRANSLATION,
        )
        val offset = remember(currentKey, viewModel) { viewModel.paperOffset(currentKey) }
            .collectAsStateWithLifecycle(initialValue = 0L)
        val running = ready && motion.spatialMotionEnabled
        val exact = remember(currentKey) { mutableDoubleStateOf(viewModel.paperPosition.value.toDouble()) }
        // Read frame time in the ink layer. Recompose only when a phrase boundary changes.
        LaunchedEffect(currentKey, running, lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                if (running) {
                    val clock = SmoothLyricClock()
                    val sample = MutableLyricPlaybackClockSample()
                    while (isActive) withFrameNanos { frame ->
                        if (viewModel.samplePaperClock(currentKey, sample)) {
                            exact.doubleValue = clock.sample(
                                frameNanos = frame,
                                rawPositionMs = sample.positionMs,
                                isPlaying = sample.isActuallyPlaying,
                                playbackSpeed = sample.playbackSpeed,
                                isBuffering = sample.isBuffering,
                                seekRevision = sample.seekRevision,
                            )
                        }
                    }
                } else {
                    viewModel.paperPosition.collect { exact.doubleValue = it.toDouble() }
                }
            }
        }
        val time = remember(exact, offset) { { (exact.doubleValue + offset.value).coerceAtLeast(0.0) } }
        val index by remember(page, currentKey, time) {
            derivedStateOf(structuralEqualityPolicy()) { page.indexAt(time().toLong()) }
        }
        AnimatedContent(
            targetState = index, contentAlignment = Alignment.Center,
            modifier = ink,
            transitionSpec = {
                if (motion.spatialMotionEnabled) {
                    // Keep the total duration. Clear the old translation before the next
                    // phrase can paint over it, even on tightly spaced lines.
                    val enter = fadeIn(motion.optical(165, delayMillis = 75)) +
                        slideInVertically(motion.optical(205, delayMillis = 40)) { it / 10 }
                    val exit = fadeOut(motion.optical(90)) +
                        slideOutVertically(motion.optical(130)) { -it / 12 }
                    (enter togetherWith exit).using(null)
                } else fadeIn(motion.optical(0)) togetherWith fadeOut(motion.optical(0))
            }, label = "paperLyricLine",
        ) { i ->
            val line = page.lines[i]
            val second = (if (translation) resolvePaperLyricSubtitle(line, subtitleMode) else null)
                ?: page.lines.getOrNull(i + 1)?.text
            PaperVerse(line.text, second, line, time, page.timeline.window(i)?.end)
        }
    }
}

internal data class PaperLyricWordSpan(
    val timeMs: Long,
    val durationMs: Long,
    val leftPx: Float,
    val rightPx: Float,
)

/**
 * Computes horizontal scroll offset (px, >= 0) for a single-line paper lyric or translation.
 * - Returns 0 when the text fits within [viewportWidthPx] or motion is disabled.
 * - When LTR [wordSpans] are available, smoothly follows the singing syllable around ~48% of the viewport.
 * - Otherwise pans smoothly across the line duration with gentle head (14%) and tail (14%) holds.
 */
internal fun computePaperLyricScrollPx(
    contentWidthPx: Float,
    viewportWidthPx: Float,
    nowMs: Double,
    lineStartMs: Long,
    lineEndMs: Long?,
    wordSpans: List<PaperLyricWordSpan> = emptyList(),
    motionEnabled: Boolean = true,
): Float {
    val maxScroll = (contentWidthPx - viewportWidthPx).coerceAtLeast(0f)
    if (!motionEnabled || maxScroll <= 0.5f || viewportWidthPx <= 0f) return 0f
    if (wordSpans.isNotEmpty() && wordSpans.last().rightPx >= wordSpans.first().leftPx) {
        val cursorX = resolvePaperLyricCursorX(wordSpans, nowMs, contentWidthPx)
        return (cursorX - viewportWidthPx * 0.48f).coerceIn(0f, maxScroll)
    }
    val durationMs = if (lineEndMs != null && lineEndMs > lineStartMs) {
        (lineEndMs - lineStartMs).coerceAtLeast(1_000L)
    } else {
        maxOf(3_200L, (maxScroll * 9f).toLong() + 1_400L)
    }
    val progress = ((nowMs - lineStartMs) / durationMs.toDouble()).coerceIn(0.0, 1.0).toFloat()
    val t = ((progress - 0.14f) / 0.72f).coerceIn(0f, 1f)
    val smooth = t * t * (3f - 2f * t)
    return maxScroll * smooth
}

private fun resolvePaperLyricCursorX(
    spans: List<PaperLyricWordSpan>,
    nowMs: Double,
    contentWidthPx: Float,
): Float {
    val first = spans.first()
    if (nowMs <= first.timeMs) return first.leftPx
    var prev = first
    for (i in spans.indices) {
        val w = spans[i]
        val endMs = w.timeMs + w.durationMs
        if (i > 0 && nowMs < w.timeMs) {
            val prevEnd = prev.timeMs + prev.durationMs
            val gap = (w.timeMs - prevEnd).toDouble()
            val t = if (gap > 1.0) ((nowMs - prevEnd) / gap).coerceIn(0.0, 1.0).toFloat() else 1f
            return prev.rightPx + (w.leftPx - prev.rightPx) * t
        }
        if (nowMs < endMs) {
            val t = if (w.durationMs > 0L) ((nowMs - w.timeMs) / w.durationMs.toDouble()).coerceIn(0.0, 1.0).toFloat() else 1f
            return w.leftPx + (w.rightPx - w.leftPx) * t
        }
        prev = w
    }
    return maxOf(spans.last().rightPx, contentWidthPx)
}

@Composable
private fun PaperScrollingTrack(
    contentWidthPx: Int,
    viewportWidthPx: Int,
    scrollPx: () -> Float,
    verticalHeadroomTop: Dp = 0.dp,
    verticalHeadroomBottom: Dp = 0.dp,
    content: @Composable (Modifier) -> Unit,
) {
    val density = LocalDensity.current
    val overflows = contentWidthPx > viewportWidthPx && viewportWidthPx > 0
    if (!overflows) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = verticalHeadroomTop, bottom = verticalHeadroomBottom),
            contentAlignment = Alignment.Center,
        ) {
            content(Modifier)
        }
        return
    }
    val endPadPx = with(density) { 4.dp.roundToPx() }
    val trackedWidthPx = contentWidthPx + endPadPx * 2
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithCache {
                val fadePx = minOf(18.dp.toPx(), size.width * 0.14f).coerceAtLeast(1f)
                val leftEraseBrush = Brush.horizontalGradient(
                    colors = listOf(Color.White, Color.Transparent),
                    startX = 0f,
                    endX = fadePx,
                )
                val rightEraseBrush = Brush.horizontalGradient(
                    colors = listOf(Color.Transparent, Color.White),
                    startX = (size.width - fadePx).coerceAtLeast(0f),
                    endX = size.width,
                )
                onDrawWithContent {
                    drawContent()
                    val maxScroll = (trackedWidthPx - size.width).coerceAtLeast(0f)
                    if (maxScroll <= 0.5f || size.width <= 1f) return@onDrawWithContent
                    val scroll = scrollPx().coerceIn(0f, maxScroll)
                    val leftStrength = (scroll / fadePx).coerceIn(0f, 1f)
                    val rightStrength = ((maxScroll - scroll) / fadePx).coerceIn(0f, 1f)
                    if (leftStrength > 0.01f) {
                        drawRect(
                            brush = leftEraseBrush,
                            topLeft = Offset.Zero,
                            size = Size(fadePx, size.height),
                            alpha = leftStrength,
                            blendMode = BlendMode.DstOut,
                        )
                    }
                    if (rightStrength > 0.01f) {
                        drawRect(
                            brush = rightEraseBrush,
                            topLeft = Offset((size.width - fadePx).coerceAtLeast(0f), 0f),
                            size = Size(fadePx, size.height),
                            alpha = rightStrength,
                            blendMode = BlendMode.DstOut,
                        )
                    }
                }
            }
            .padding(top = verticalHeadroomTop, bottom = verticalHeadroomBottom),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier.layout { measurable, constraints ->
                val unbounded = Constraints(
                    minWidth = 0,
                    maxWidth = Constraints.Infinity,
                    minHeight = 0,
                    maxHeight = constraints.maxHeight,
                )
                val placeable = measurable.measure(unbounded)
                val viewportW = constraints.maxWidth
                val maxScroll = (placeable.width - viewportW).coerceAtLeast(0).toFloat()
                layout(viewportW, placeable.height) {
                    placeable.placeWithLayer(0, 0) {
                        translationX = -scrollPx().coerceIn(0f, maxScroll)
                    }
                }
            }.padding(horizontal = 4.dp),
        ) {
            content(Modifier)
        }
    }
}

// Small printer's ornament, warm stock and serif typography echo the print without adding a panel.
@Composable
private fun PaperVerse(
    text: String, second: String?, line: LyricLine? = null, time: (() -> Double)? = null, end: Long? = null,
) {
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 23.dp), contentAlignment = Alignment.Center) {
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val motion = LocalSongMotion.current
        val measureWidth = constraints.maxWidth
        val available = constraints.maxHeight
        val fontMetrics = remember { PlatformTextStyle(includeFontPadding = true) }

        if (line != null && time != null) {
            val drawableWords = remember(line) { drawableLyricWords(line) }
            val timed = drawableWords.isNotEmpty()
            val singleLineConstraints = Constraints(maxWidth = Constraints.Infinity)
            // Keep lyrics upright Serif with generous lineHeight so CJK/Kana/Latin ascenders,
            // descenders (g/y/p/q), and karaoke wave lift are never vertically or horizontally clipped.
            val (mainStyle, mainLayout, mainOverflows) = remember(text, timed, measurer, measureWidth) {
                val base = TextStyle(
                    fontFamily = FontFamily.Serif,
                    fontSize = 17.sp,
                    lineHeight = 24.sp,
                    fontStyle = FontStyle.Normal,
                    textAlign = TextAlign.Center,
                    platformStyle = fontMetrics,
                    shadow = if (timed) Shadow.None else Shadow(Color(0x570E0C08), Offset(0f, 2f), 5f),
                )
                val wide17 = measurer.measure(
                    text, style = base, constraints = singleLineConstraints, maxLines = 1, softWrap = false,
                )
                if (wide17.size.width <= measureWidth) {
                    Triple(base, wide17, false)
                } else {
                    val compact = base.copy(fontSize = 15.5.sp, lineHeight = 22.sp)
                    val wide155 = measurer.measure(
                        text, style = compact, constraints = singleLineConstraints, maxLines = 1, softWrap = false,
                    )
                    val overflows = wide155.size.width > measureWidth
                    val finalStyle = if (overflows) compact.copy(textAlign = TextAlign.Start) else compact
                    val finalLayout = if (overflows) {
                        measurer.measure(
                            text, style = finalStyle, constraints = singleLineConstraints, maxLines = 1, softWrap = false,
                        )
                    } else wide155
                    Triple(finalStyle, finalLayout, overflows)
                }
            }
            val wordSpans = remember(mainLayout, drawableWords, mainOverflows) {
                if (!mainOverflows || drawableWords.isEmpty()) emptyList()
                else mainLayout.lyricInkCues(drawableWords).mapNotNull { cue ->
                    if (cue.slices.isEmpty()) null else PaperLyricWordSpan(
                        timeMs = cue.word.timeMs,
                        durationMs = cue.word.durationMs,
                        leftPx = cue.slices.minOf { it.left },
                        rightPx = cue.slices.maxOf { it.right },
                    )
                }
            }
            val secondaryStyleBase = remember(fontMetrics) {
                TextStyle(
                    fontFamily = FontFamily.Serif,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    fontStyle = FontStyle.Normal,
                    textAlign = TextAlign.Center,
                    platformStyle = fontMetrics,
                )
            }
            val (secondStyle, secondLayout, secondOverflows) = remember(
                measurer, second, secondaryStyleBase, measureWidth,
            ) {
                if (second == null) Triple(secondaryStyleBase, null, false)
                else {
                    val measured = measurer.measure(
                        second, style = secondaryStyleBase, constraints = singleLineConstraints,
                        maxLines = 1, softWrap = false,
                    )
                    val overflows = measured.size.width > measureWidth
                    val resolvedStyle = if (overflows) secondaryStyleBase.copy(textAlign = TextAlign.Start) else secondaryStyleBase
                    Triple(resolvedStyle, measured, overflows)
                }
            }
            val secondHeightPx = secondLayout?.size?.height ?: 0
            val secondGapPx = with(density) { 1.dp.roundToPx() }
            val secondTotalPx = if (secondHeightPx > 0) secondHeightPx + secondGapPx + with(density) { 2.dp.roundToPx() } else 0
            val comfortableMainPx = mainLayout.size.height + with(density) { 7.dp.roundToPx() }
            val compactHeadroom = second != null && secondHeightPx > 0 && available < comfortableMainPx + secondTotalPx
            val mainHeadroomTop = if (compactHeadroom) 3.dp else 5.dp
            val mainHeadroomBottom = if (compactHeadroom) 1.dp else 2.dp
            val mainTotalPx = mainLayout.size.height + with(density) { (mainHeadroomTop + mainHeadroomBottom).roundToPx() }
            val roomForSecondLine = second != null && secondHeightPx > 0 &&
                available >= mainTotalPx + secondTotalPx
            val ornamentTotalPx = with(density) { 7.dp.roundToPx() }
            val showOrnament = available >= mainTotalPx + (if (roomForSecondLine) secondTotalPx else 0) + ornamentTotalPx
            val glowPadHorizontalPx = with(density) { 8.dp.roundToPx() }
            val mainScrollWidthPx = (mainLayout.size.width + if (mainOverflows) glowPadHorizontalPx else 0).toFloat()
            val mainScrollProvider: () -> Float = remember(
                mainScrollWidthPx, measureWidth, time, line.sungStartMs, end, wordSpans, motion.spatialMotionEnabled,
            ) {
                {
                    computePaperLyricScrollPx(
                        contentWidthPx = mainScrollWidthPx,
                        viewportWidthPx = measureWidth.toFloat(),
                        nowMs = time(),
                        lineStartMs = line.sungStartMs,
                        lineEndMs = end,
                        wordSpans = wordSpans,
                        motionEnabled = motion.spatialMotionEnabled,
                    )
                }
            }
            val secondWidthPx = ((secondLayout?.size?.width ?: 0) + if (secondOverflows) glowPadHorizontalPx else 0).toFloat()
            val secondScrollProvider: () -> Float = remember(
                secondWidthPx, measureWidth, time, line.sungStartMs, end, motion.spatialMotionEnabled,
            ) {
                {
                    computePaperLyricScrollPx(
                        contentWidthPx = secondWidthPx,
                        viewportWidthPx = measureWidth.toFloat(),
                        nowMs = time(),
                        lineStartMs = line.sungStartMs,
                        lineEndMs = end,
                        motionEnabled = motion.spatialMotionEnabled,
                    )
                }
            }
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                if (showOrnament) {
                    PaperCaptionOrnament()
                    Spacer(Modifier.height(1.dp))
                }
                PaperScrollingTrack(
                    contentWidthPx = mainLayout.size.width,
                    viewportWidthPx = measureWidth,
                    scrollPx = mainScrollProvider,
                    verticalHeadroomTop = mainHeadroomTop,
                    verticalHeadroomBottom = mainHeadroomBottom,
                ) { trackModifier ->
                    if (timed) {
                        WordTimedLyricText(
                            line = line,
                            active = true,
                            lyricPositionMs = { time().toLong() },
                            style = mainStyle,
                            modifier = if (mainOverflows) trackModifier else trackModifier.fillMaxWidth(),
                            lyricPositionExactMs = time,
                            singStartMs = line.sungStartMs,
                            singEndMs = end,
                            singleLine = true,
                        )
                    } else {
                        Text(
                            text = text,
                            style = mainStyle,
                            color = Color(0xFFFFF9ED),
                            modifier = trackModifier,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Clip,
                        )
                    }
                }
                if (roomForSecondLine && secondLayout != null) {
                    val secondText = second ?: ""
                    Spacer(Modifier.height(1.dp))
                    PaperScrollingTrack(
                        contentWidthPx = secondLayout.size.width,
                        viewportWidthPx = measureWidth,
                        scrollPx = secondScrollProvider,
                        verticalHeadroomTop = 1.dp,
                        verticalHeadroomBottom = 1.dp,
                    ) { trackModifier ->
                        Text(
                            text = secondText,
                            style = secondStyle,
                            color = Color(0xB5FFF4DF),
                            modifier = if (secondOverflows) trackModifier else trackModifier.fillMaxWidth(),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Clip,
                        )
                    }
                }
            }
            return@BoxWithConstraints
        }

        // Comment quote path (up to 2 lines + author attribution below).
        val bounds = Constraints(maxWidth = measureWidth)
        val (type, layout) = remember(text, measurer, measureWidth, available) {
            val style = TextStyle(
                fontFamily = FontFamily.Serif, fontSize = 17.sp, lineHeight = 22.sp,
                fontStyle = if (text.any { it in 'A'..'Z' || it in 'a'..'z' }) FontStyle.Italic else FontStyle.Normal,
                textAlign = TextAlign.Center, platformStyle = fontMetrics,
                shadow = Shadow(Color(0x570E0C08), Offset(0f, 2f), 5f),
            )
            val full = measurer.measure(text, style = style, constraints = bounds, maxLines = 2)
            val resolved = if (full.hasVisualOverflow || full.lineCount > 1 || full.size.height > available) {
                style.copy(fontSize = 15.sp, lineHeight = 20.sp)
            } else style
            val actual = if (resolved === style) full else measurer.measure(
                text, style = resolved, constraints = bounds, maxLines = 2,
            )
            resolved to actual
        }
        val rows = layout.lineCount
        val secondaryStyle = remember(fontMetrics) {
            TextStyle(
                fontFamily = FontFamily.Serif, fontSize = 12.sp, lineHeight = 17.sp,
                textAlign = TextAlign.Center, platformStyle = fontMetrics,
            )
        }
        val secondHeight = remember(measurer, second, secondaryStyle, measureWidth) {
            if (second == null) 0 else measurer.measure(
                second, style = secondaryStyle, constraints = bounds,
                overflow = TextOverflow.Ellipsis, maxLines = 1,
            ).size.height
        }
        val space = available - layout.size.height - with(density) { 4.dp.roundToPx() }
        val secondarySpace = secondHeight + with(density) { 3.dp.roundToPx() }
        val roomForSecondLine = secondHeight > 0 && space >= secondarySpace &&
            maxHeight >= (if (rows == 1) 45.dp else 60.dp)
        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text, style = type, color = Color(0xFFFFF9ED),
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (roomForSecondLine && second != null) {
                Spacer(Modifier.height(3.dp))
                Text(
                    second, style = secondaryStyle, color = Color(0xB5FFF4DF),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun DailyShelfListHint(onShowList: () -> Unit, swipeProgress: () -> Float, modifier: Modifier = Modifier) {
    val motion = LocalSongMotion.current
    val cue = remember { Animatable(0f) }
    val introAlpha = remember { Animatable(1f) }
    val latestMotion by rememberUpdatedState(motion)
    val layoutDirection = LocalLayoutDirection.current
    val iconSize = 22.dp
    val interactions = remember { MutableInteractionSource() }
    val ready by remember(swipeProgress) { derivedStateOf { swipeProgress() >= 1f } }
    LaunchedEffect(Unit) {
        delay(1600L)
        introAlpha.animateTo(0f, latestMotion.optical(220))
    }
    LaunchedEffect(motion) {
        if (motion.spatialMotionEnabled) {
            cue.animateTo(1f, motion.response(650))
            cue.animateTo(0f, motion.response(1000))
        } else cue.snapTo(0f)
    }
    Box(modifier.fillMaxWidth().padding(horizontal = RecommendationHorizontalPadding).height(DailyShelfListHintHeight)
        .testTag("daily_shelf_list_hint").clip(RoundedCornerShape(24.dp))
        .semantics {
            contentDescription = "查看歌曲列表"
            stateDescription = if (ready) "松开查看歌曲列表" else "上滑或点击查看歌曲列表"
        }
        .clickable(interactionSource = interactions, indication = null, role = Role.Button, onClick = onShowList),
        contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().drawWithCache {
            val center = Offset(size.width * .5f, size.height * .55f)
            val radius = 24.dp.toPx()
            val glowBrush = Brush.radialGradient(
                listOf(SoftLiquidPearlWhite.copy(alpha = .24f), Color.Transparent),
                center = center,
                radius = radius,
            )
            onDrawBehind {
                val strength = maxOf(cue.value, swipeProgress().coerceIn(0f, 1f))
                if (strength <= .001f) return@onDrawBehind
                drawCircle(glowBrush, radius = radius, center = center, alpha = strength)
            }
        })
        Row(Modifier.align(Alignment.BottomCenter).graphicsLayer {
            val strength = maxOf(cue.value, swipeProgress().coerceIn(0f, 1f))
            translationY = -6.dp.toPx() -
                (if (motion.spatialMotionEnabled) 3.dp.toPx() * strength else 0f)
            val direction = if (layoutDirection == LayoutDirection.Ltr) 1f else -1f
            translationX = (size.width - iconSize.toPx()) * .5f * (1f - introAlpha.value) * direction
            alpha = .76f + .24f * strength
        }, horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.KeyboardArrowUp, null, Modifier.size(iconSize), tint = SoftLiquidPearlWhite)
            Text("上滑查看歌曲列表",
                modifier = Modifier.graphicsLayer { alpha = introAlpha.value }.clearAndSetSemantics { },
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.SansSerif,
                    fontSize = 12.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium),
                color = SoftLiquidPearlWhite, maxLines = 1)
        }
    }
}
