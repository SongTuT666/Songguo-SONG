package com.songguomusic.app.lyrics

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricTimingSource
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.theme.songTextColor
import kotlinx.coroutines.delay

/** Text 始终负责排版、无障碍和字形。时钟与声部强度只在绘制阶段读取。 */
@Composable
internal fun WordTimedLyricText(
    line: LyricLine,
    active: Boolean,
    lyricPositionMs: () -> Long,
    style: TextStyle,
    modifier: Modifier = Modifier,
    lyricPositionExactMs: (() -> Double)? = null,
    vocalGain: (Double) -> Float = { 1f },
    singStartMs: Long = line.timeMs,
    singEndMs: Long? = null,
    enhanced: Boolean = true,
    preparation: LyricPreparation? = null,
    onWrappedWords: ((TextLayoutResult, List<LyricWord>) -> Unit)? = null,
) {
    val position = rememberUpdatedState(lyricPositionMs)
    val exact = rememberUpdatedState(lyricPositionExactMs)
    val gain = rememberUpdatedState(vocalGain)
    val ink = songTextColor(Color.White)
    val motionSpec = LocalSongMotion.current
    val motion = motionSpec.spatialMotionEnabled && enhanced
    val enhancedNow = rememberUpdatedState(motion)
    val words = remember(line) { drawableLyricWords(line) }
    if (words.isEmpty()) {
        // Keep the same Text through both sides of the transition. Removing a dimmed
        // draw modifier at the boundary used to expose one full-white frame.
        val weight = animateFloatAsState(
            if (active && motion) 1f else 0f, motionSpec.optical(180), label = "wholeLineLight",
        )
        val marked = if (active) modifier.testTag("lyrics_line_timed_line") else modifier
        Text(
            text = line.text, style = style, color = ink,
            onTextLayout = onWrappedWords?.let { report -> { result -> report(result, emptyList()) } },
            modifier = marked.graphicsLayer {
                val blend = weight.value
                val light = if (active && motion) {
                    val now = exact.value?.invoke() ?: position.value().toDouble()
                    lyricLineLight(now, singStartMs, singEndMs, gain.value(now))
                } else LYRIC_REST_LIGHT
                alpha = lyricLineBlend(blend, light)
                compositingStrategy = CompositingStrategy.ModulateAlpha
            },
        )
        return
    }
    val layout = remember(line.text) { mutableStateOf<TextLayoutResult?>(null) }
    // The same slot owns the pending and singing glyphs. Do not retain scrolled-off
    // rows or remeasure Text. Construct from its actual layout between transitions.
    val cache = if (active || preparation != null) {
        val density = LocalDensity.current
        val holder = remember(line, ink, density) { LyricInkCache() }
        DisposableEffect(holder) { onDispose { holder.release() } }
        if (preparation != null && !active) {
            LaunchedEffect(holder, singStartMs) {
                var remaining = singStartMs - position.value()
                while (remaining > 6_000L) {
                    // Slow songs / long gaps: sleep until the pre-warm window opens instead of bailing out.
                    delay((remaining - 5_500L).coerceAtMost(5_000L))
                    remaining = singStartMs - position.value()
                }
                if (remaining < LYRIC_PREPARATION_MIN_MS) return@LaunchedEffect
                delay(lyricPreparationDelayMs(remaining, preparation))
                val result = layout.value ?: return@LaunchedEffect
                if (singStartMs - position.value() < 55L || result.size.width.toLong() * result.size.height > 2_097_152L)
                    return@LaunchedEffect
                with(density) {
                    holder.prepare(result, words, ink, 7.dp.toPx(), 3.dp.toPx(), 2.2.dp.toPx()) { layout.value === result }
                }
            }
        }
        holder
    } else null
    val highlight = if (active && cache != null) {
        remember(cache, singStartMs, singEndMs) {
            Modifier.testTag("lyrics_word_timed_line").drawWithCache {
                val featherPx = 7.dp.toPx()
                val radiusPx = 3.dp.toPx()
                val liftPx = 2.2.dp.toPx()
                val cachedLayout = layout.value
                val cachedRenderer = cachedLayout?.let { cache.renderer(it, words, ink, featherPx, radiusPx, liftPx) }
                onDrawWithContent {
                    val result = cachedLayout ?: layout.value
                    if (result == null) {
                        // Avoid a 1-frame 100% full-white flash before onTextLayout publishes.
                        return@onDrawWithContent
                    }
                    val renderer = if (result === cachedLayout) cachedRenderer else {
                        cache.renderer(result, words, ink, featherPx, radiusPx, liftPx)
                    }
                    val now = exact.value?.invoke() ?: position.value().toDouble()
                    val animate = enhancedNow.value
                    val strength = if (animate) lyricVocalGain(gain.value(now)) else 1f
                    if (renderer != null) {
                        renderer.draw(drawContext.canvas.nativeCanvas, now, strength, animate)
                    } else {
                        // 只知道句界时不推断词位，也不把估算词时长作为句尾。
                        val alpha = if (animate) lyricLineLight(now, singStartMs, singEndMs, strength) else 1f
                        drawText(result, color = ink.copy(alpha = ink.alpha * alpha))
                    }
                }
            }
        }
    } else Modifier
    Text(
        text = line.text,
        style = style,
        color = ink,
        modifier = modifier.then(highlight),
        onTextLayout = {
            layout.value = it
            onWrappedWords?.invoke(it, words)
        },
    )
}

private val lyricGrapheme = Regex("\\X")

/** 不完整的时间标记绝不切开字形。保留原始词，退到行级表现。 */
internal fun drawableLyricWords(line: LyricLine): List<LyricWord> {
    if (line.wordTimingsEstimated || line.words.isEmpty() ||
        (line.timingSource != LyricTimingSource.NATIVE_WORD &&
            line.timingSource != LyricTimingSource.AI_ALIGNED &&
            line.timingSource != LyricTimingSource.VOCAL_GUIDED)
    ) return emptyList()
    val text = line.text
    val boundaries = BooleanArray(text.length + 1)
    boundaries[0] = true
    for (match in lyricGrapheme.findAll(text)) boundaries[match.range.last + 1] = true
    val words = ArrayList<LyricWord>(line.words.size)
    var previousEnd = 0
    for (word in line.words) {
        val from = word.startChar
        val to = word.endChar
        if (from < previousEnd || from !in text.indices || to !in (from + 1)..text.length ||
            word.timeMs < 0 || word.durationMs < 0 || word.durationMs > Long.MAX_VALUE - word.timeMs ||
            word.text.length != to - from || !text.regionMatches(from, word.text, 0, word.text.length) ||
            !boundaries[from] || !boundaries[to]
        ) return emptyList()
        previousEnd = to
        var start = from
        var end = to
        while (start < end && text[start].isWhitespace() && boundaries[start + 1]) start++
        while (end > start && text[end - 1].isWhitespace() && boundaries[end - 1]) end--
        if (start < end) {
            words.add(if (start == from && end == to) word else
                word.copy(text = text.substring(start, end), startChar = start, endChar = end))
        }
    }
    return words
}

/**
 * 对每个排版行、每个双向文本 run 分别取字形区域。先按逻辑顺序累计宽度，
 * 再在每一段内部反转 RTL 坐标，跨行时共用一个词进度。
 */
internal fun TextLayoutResult.lyricInkCues(words: List<LyricWord>): List<LyricInkCue> {
    val size = layoutInput.text.length
    if (size !in 1..8192 || words.any { it.endChar > size }) return emptyList()
    val boxes = FloatArray(4 * size)
    multiParagraph.fillBoundingBoxes(TextRange(0, size), boxes, 0)
    return words.map { lyricInkCue(it, boxes) }.filter { it.width > 0f }
}

private fun TextLayoutResult.lyricInkCue(word: LyricWord, boxes: FloatArray): LyricInkCue {
    val text = layoutInput.text.text
    val slices = ArrayList<LyricInkSlice>()
    val first = getLineForOffset(word.startChar)
    val last = getLineForOffset(word.endChar - 1)
    for (row in first..last) {
        var offset = maxOf(word.startChar, getLineStart(row))
        val end = minOf(word.endChar, getLineEnd(row, visibleEnd = true))
        while (offset < end) {
            val direction = getBidiRunDirection(offset)
            var next = offset + Character.charCount(text.codePointAt(offset))
            while (next < end && getBidiRunDirection(next) == direction) {
                next += Character.charCount(text.codePointAt(next))
            }
            // 字框按 UTF-16 偏移存储，组合序列中有宽度的部分可能只占一个偏移。
            var left = Float.POSITIVE_INFINITY
            var right = Float.NEGATIVE_INFINITY
            while (offset < next) {
                val i = 4 * offset++
                left = minOf(left, boxes[i], boxes[i + 2])
                right = maxOf(right, boxes[i], boxes[i + 2])
            }
            if (right > left) slices.add(LyricInkSlice(row, left, right, direction == ResolvedTextDirection.Rtl))
        }
    }
    return LyricInkCue(word, slices)
}

/**
 * Restrained single-line word-by-word preview for the player cover screen.
 * Keeps zero bitmap overhead, smooth line cross-slide, and crisp horizontal sweep on row 0.
 */
@Composable
internal fun CoverSingleLineLyricPreview(
    fallbackText: String,
    line: LyricLine?,
    lyricPositionExactMs: () -> Double,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    val motion = LocalSongMotion.current
    val displayText = line?.text?.takeIf(String::isNotBlank) ?: fallbackText
    val transitionKey = if (line != null) "${line.timeMs}:$displayText" else displayText
    val exact = rememberUpdatedState(lyricPositionExactMs)
    val ink = songTextColor(Color.White)

    AnimatedContent(
        targetState = Pair(transitionKey, line to displayText),
        contentKey = { it.first },
        transitionSpec = {
            if (!motion.animationsEnabled) {
                fadeIn(motion.optical(0)) togetherWith fadeOut(motion.optical(0))
            } else {
                (fadeIn(motion.optical(210)) + slideInVertically(motion.optical(230)) { it / 4 }) togetherWith
                    (fadeOut(motion.optical(145)) + slideOutVertically(motion.optical(155)) { -it / 5 })
            }
        },
        modifier = modifier,
        label = "coverSingleLineLyric",
    ) { (_, payload) ->
        val (targetLine, text) = payload
        val words = remember(targetLine) { targetLine?.let(::drawableLyricWords).orEmpty() }
        if (words.isEmpty() || !motion.spatialMotionEnabled) {
            Text(
                text = text,
                style = style,
                color = ink.copy(alpha = 0.58f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            val layoutHolder = remember(targetLine) { mutableStateOf<TextLayoutResult?>(null) }
            val cuesHolder = remember(targetLine) { mutableStateOf<List<LyricInkCue>>(emptyList()) }
            Text(
                text = text,
                style = style,
                // Keep full alpha=1f on the layout style so Brush-based drawText does NOT
                // multiply brightInk/dimInk by a dimmed style alpha (which previously made
                // swept words ~0.41f and then jumped to 0.94f on allDone).
                color = ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { result ->
                    layoutHolder.value = result
                    // Only cue slices that actually laid out on visible row 0.
                    val visibleEnd = result.getLineEnd(0, visibleEnd = true).coerceAtMost(text.length)
                    val visibleWords = words.filter { it.startChar < visibleEnd }.map { word ->
                        if (word.endChar <= visibleEnd) word
                        else word.copy(
                            text = text.substring(word.startChar, visibleEnd),
                            endChar = visibleEnd,
                        )
                    }
                    cuesHolder.value = if (visibleWords.isNotEmpty()) result.lyricInkCues(visibleWords) else emptyList()
                },
                modifier = Modifier.drawWithCache {
                    val featherPx = 14.dp.toPx()
                    val dimInk = ink.copy(alpha = 0.48f)
                    val brightInk = ink.copy(alpha = 0.94f)
                    onDrawWithContent {
                        val result = layoutHolder.value ?: return@onDrawWithContent
                        val cues = cuesHolder.value
                        if (cues.isEmpty()) {
                            drawText(result, color = dimInk)
                            return@onDrawWithContent
                        }
                        val now = exact.value()
                        var litEdge = 0f
                        var anyStarted = false
                        var allDone = true
                        for (i in cues.indices) {
                            val cue = cues[i]
                            val cov = cue.coverage(now)
                            if (cov < 1f) allDone = false
                            if (cov <= 0f) continue
                            anyStarted = true
                            val slice = cue.slices.firstOrNull { it.row == 0 } ?: continue
                            val edge = if (slice.rtl) slice.right else slice.left + slice.width * cov
                            if (edge > litEdge) litEdge = edge
                        }
                        val maxRight = size.width.coerceAtLeast(1f)
                        if (!anyStarted || litEdge <= 0.5f) {
                            drawText(result, color = dimInk)
                        } else if (allDone || litEdge >= maxRight - 0.5f) {
                            drawText(result, color = brightInk)
                        } else {
                            val clampedEdge = litEdge.coerceIn(0f, maxRight)
                            val featherStart = (clampedEdge - featherPx).coerceAtLeast(0f)
                            val stopBright = (featherStart / maxRight).coerceIn(0f, 1f)
                            val stopDim = (clampedEdge / maxRight).coerceIn(stopBright, 1f)
                            drawText(
                                textLayoutResult = result,
                                brush = Brush.horizontalGradient(
                                    colorStops = arrayOf(
                                        0f to brightInk,
                                        stopBright to brightInk,
                                        stopDim to dimInk,
                                        1f to dimInk,
                                    ),
                                    startX = 0f,
                                    endX = maxRight,
                                ),
                                alpha = 1f,
                            )
                        }
                    }
                },
            )
        }
    }
}
