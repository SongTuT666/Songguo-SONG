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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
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
import com.songguomusic.app.player.MutableLyricPlaybackClockSample
import com.songguomusic.app.player.isSystemLyricCreditOrNoticeLine
import com.songguomusic.app.player.isValidSystemTranslation
import com.songguomusic.app.ui.components.SoftLiquidPearlWhite
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.theme.SongText as Text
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
                            exact.doubleValue = clock.sample(frame, sample.positionMs,
                                sample.isActuallyPlaying, sample.playbackSpeed)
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
            val second = line.translation?.takeIf { translation && isValidSystemTranslation(line.text, it) }
                ?: page.lines.getOrNull(i + 1)?.text
            PaperVerse(line.text, second, line, time, page.timeline.window(i)?.end)
        }
    }
}

// Small printer's ornament, warm stock and serif italics echo the print without adding a panel.
@Composable
private fun PaperVerse(
    text: String, second: String?, line: LyricLine? = null, time: (() -> Double)? = null, end: Long? = null,
) {
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 23.dp), contentAlignment = Alignment.Center) {
        val measurer = rememberTextMeasurer()
        val measureWidth = constraints.maxWidth
        val available = constraints.maxHeight
        val lyric = line != null
        val timed = !line?.words.isNullOrEmpty()
        val bounds = Constraints(maxWidth = measureWidth)
        // The karaoke renderer turns the text layout into an alpha mask. A text shadow would
        // become a second strip of white ink, cut off at the mask's lower edge.
        val fontMetrics = if (lyric) PlatformTextStyle(includeFontPadding = true) else null
        val (type, layout) = remember(text, lyric, timed, measurer, measureWidth, available) {
            val style = TextStyle(fontFamily = FontFamily.Serif, fontSize = 17.sp, lineHeight = 21.sp,
                fontStyle = if (text.any { it in 'A'..'Z' || it in 'a'..'z' }) FontStyle.Italic else FontStyle.Normal,
                textAlign = TextAlign.Center, platformStyle = fontMetrics,
                shadow = if (timed) Shadow.None else Shadow(Color(0x570E0C08), Offset(0f, 2f), 5f))
            val full = measurer.measure(text, style = style, constraints = bounds, maxLines = 2)
            val resolved = if (full.hasVisualOverflow || full.lineCount > 1 || full.size.height > available) {
                style.copy(fontSize = 15.sp, lineHeight = 19.sp)
            } else style
            val actual = if (resolved === style) full else measurer.measure(text,
                style = resolved, constraints = bounds, maxLines = 2)
            resolved to actual
        }
        val fits = !layout.hasVisualOverflow && layout.size.height <= available
        val rows = layout.lineCount
        val secondaryStyle = remember(lyric) {
            TextStyle(fontFamily = FontFamily.Serif, fontSize = 12.sp, lineHeight = 16.sp,
                textAlign = TextAlign.Center, platformStyle = fontMetrics)
        }
        // Use actual glyph heights for this font size and script. A partly visible line looks
        // like a broken baseline, so give up the ornament before giving up the second line.
        val secondHeight = remember(measurer, second, secondaryStyle, measureWidth) {
            if (second == null) 0 else measurer.measure(second, style = secondaryStyle, constraints = bounds,
                overflow = TextOverflow.Ellipsis, maxLines = 1).size.height
        }
        val density = LocalDensity.current
        val space = available - layout.size.height - with(density) { 4.dp.roundToPx() }
        val secondarySpace = secondHeight + with(density) { 3.dp.roundToPx() }
        val roomForSecondLine = secondHeight > 0 && (rows == 1 || !lyric) &&
            space >= secondarySpace && maxHeight >= (if (rows == 1) 45.dp else 60.dp)
        val ornament = lyric && maxHeight >= 60.dp && rows == 1 &&
            space >= with(density) { 11.dp.roundToPx() } + (if (roomForSecondLine) secondarySpace else 0)
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            if (ornament) {
                PaperCaptionOrnament()
                Spacer(Modifier.height(5.dp))
            }
            if (line != null && time != null && fits && timed) {
                WordTimedLyricText(line, true, { time().toLong() }, type, Modifier.fillMaxWidth(),
                    lyricPositionExactMs = time, singStartMs = line.sungStartMs, singEndMs = end)
            } else {
                Text(text, style = type, color = Color(0xFFFFF9ED),
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (roomForSecondLine && second != null) {
                Spacer(Modifier.height(3.dp))
                Text(second, style = secondaryStyle, color = Color(0xB5FFF4DF),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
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
