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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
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
import com.songguomusic.app.data.model.LyricRubySpan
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
    singleLine: Boolean = false,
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
        val lineOnlyLayout = remember(line.text, line.rubySpans) { mutableStateOf<TextLayoutResult?>(null) }
        val rubyOverlay = if (line.rubySpans.isNotEmpty()) {
            remember(line.rubySpans, ink, style.fontSize) {
                Modifier.drawWithCache {
                    val fontSizePx = style.fontSize.toPx()
                    val rubyPaint = createLyricRubyPaint(ink, fontSizePx, density)
                    onDrawWithContent {
                        drawContent()
                        lineOnlyLayout.value?.let { result ->
                            drawLyricRubyAnnotations(
                                canvas = drawContext.canvas.nativeCanvas,
                                layout = result,
                                rubySpans = line.rubySpans,
                                paint = rubyPaint,
                                baseAlpha = ink.alpha,
                                fontSizePx = fontSizePx,
                                gapPx = 1.5.dp.toPx(),
                            )
                        }
                    }
                }
            }
        } else Modifier
        val marked = if (active) modifier.testTag("lyrics_line_timed_line") else modifier
        Text(
            text = line.text, style = style, color = ink,
            maxLines = if (singleLine) 1 else Int.MAX_VALUE,
            softWrap = !singleLine,
            onTextLayout = { result ->
                lineOnlyLayout.value = result
                onWrappedWords?.invoke(result, emptyList())
            },
            modifier = marked.graphicsLayer {
                val blend = weight.value
                val light = if (active && motion) {
                    val now = exact.value?.invoke() ?: position.value().toDouble()
                    lyricLineLight(now, singStartMs, singEndMs, gain.value(now))
                } else LYRIC_REST_LIGHT
                alpha = lyricLineBlend(blend, light)
                compositingStrategy = CompositingStrategy.ModulateAlpha
            }.then(rubyOverlay),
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
                fun currentPosMs(): Long = exact.value?.invoke()?.toLong() ?: position.value()
                var remaining = singStartMs - currentPosMs()
                while (remaining > 6_000L) {
                    // Slow songs / long gaps: sleep until the pre-warm window opens instead of bailing out.
                    delay((remaining - 5_500L).coerceAtMost(5_000L))
                    remaining = singStartMs - currentPosMs()
                }
                if (remaining < LYRIC_PREPARATION_MIN_MS) return@LaunchedEffect
                delay(lyricPreparationDelayMs(remaining, preparation))
                val result = layout.value ?: return@LaunchedEffect
                if (singStartMs - currentPosMs() < 55L || result.size.width.toLong() * result.size.height > 2_097_152L)
                    return@LaunchedEffect
                val glowRadiusDp = if (line.isBackground) 2.8.dp else 4.4.dp
                val maxLiftDp = if (line.isBackground) 1.8.dp else 3.6.dp
                with(density) {
                    holder.prepare(result, words, ink, 11.5.dp.toPx(), glowRadiusDp.toPx(), maxLiftDp.toPx()) { layout.value === result }
                }
            }
        }
        holder
    } else null
    val highlight = if (active && cache != null) {
        remember(cache, singStartMs, singEndMs, line.isBackground, line.rubySpans, style.fontSize) {
            Modifier.testTag("lyrics_word_timed_line").drawWithCache {
                val featherPx = 11.5.dp.toPx()
                val radiusPx = (if (line.isBackground) 2.8.dp else 4.4.dp).toPx()
                val liftPx = (if (line.isBackground) 1.8.dp else 3.6.dp).toPx()
                val fontSizePx = style.fontSize.toPx()
                val rubyGapPx = 1.5.dp.toPx()
                val rubyPaint = if (line.rubySpans.isNotEmpty()) createLyricRubyPaint(ink, fontSizePx, density) else null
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
                    if (rubyPaint != null && line.rubySpans.isNotEmpty()) {
                        drawLyricRubyAnnotations(
                            canvas = drawContext.canvas.nativeCanvas,
                            layout = result,
                            rubySpans = line.rubySpans,
                            paint = rubyPaint,
                            baseAlpha = ink.alpha,
                            fontSizePx = fontSizePx,
                            gapPx = rubyGapPx,
                            words = words,
                            nowMs = now,
                            enhanced = animate,
                            liftPx = liftPx,
                        )
                    }
                }
            }
        }
    } else if (line.rubySpans.isNotEmpty()) {
        remember(line.rubySpans, ink, style.fontSize) {
            Modifier.drawWithCache {
                val fontSizePx = style.fontSize.toPx()
                val rubyGapPx = 1.5.dp.toPx()
                val rubyPaint = createLyricRubyPaint(ink, fontSizePx, density)
                onDrawWithContent {
                    drawContent()
                    layout.value?.let { result ->
                        drawLyricRubyAnnotations(
                            canvas = drawContext.canvas.nativeCanvas,
                            layout = result,
                            rubySpans = line.rubySpans,
                            paint = rubyPaint,
                            baseAlpha = ink.alpha,
                            fontSizePx = fontSizePx,
                            gapPx = rubyGapPx,
                        )
                    }
                }
            }
        }
    } else Modifier
    Text(
        text = line.text,
        style = style,
        color = ink,
        maxLines = if (singleLine) 1 else Int.MAX_VALUE,
        softWrap = !singleLine,
        modifier = modifier.then(highlight),
        onTextLayout = {
            layout.value = it
            onWrappedWords?.invoke(it, words)
        },
    )
}

private fun createLyricRubyPaint(ink: Color, fontSizePx: Float, density: Float): android.graphics.Paint =
    android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = ink.copy(alpha = (ink.alpha * 0.84f).coerceIn(0f, 1f)).toArgb()
        textSize = (fontSizePx * 0.36f).coerceIn(9.5f * density, 15.5f * density)
        textAlign = android.graphics.Paint.Align.CENTER
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
    }

/**
 * Computes synchronized illumination alpha (0.42..1.00) and buoyant lift ratio (0..1) for a
 * TTML Ruby annotation from its overlapping [LyricWord] cues so furigana illuminates and floats
 * in lockstep with the sung Kanji underneath.
 */
internal fun computeRubyWordHighlight(
    span: LyricRubySpan,
    words: List<LyricWord>,
    nowMs: Double,
    enhanced: Boolean,
): Pair<Float, Float> {
    if (words.isEmpty()) return 0.84f to 0f
    var startMs = Long.MAX_VALUE
    var endMs = Long.MIN_VALUE
    var matched = 0
    for (word in words) {
        if (word.endChar > span.startChar && word.startChar < span.endChar) {
            if (word.timeMs < startMs) startMs = word.timeMs
            val wEnd = word.timeMs + word.durationMs.coerceAtLeast(1L)
            if (wEnd > endMs) endMs = wEnd
            matched++
        }
    }
    if (matched == 0 || startMs == Long.MAX_VALUE || endMs <= startMs) return 0.84f to 0f
    val durMs = (endMs - startMs).coerceAtLeast(1L)
    val syntheticWord = LyricWord(span.text, startMs, durMs, 0, span.text.length)
    val dt = nowMs - startMs
    if (dt <= 0.0) return 0.42f to 0f
    if (dt < durMs) {
        val cov = lyricWordExpressiveCoverage(syntheticWord, nowMs, singleGlyphOnset = 0)
        val alpha = (0.42f + 0.58f * cov).coerceIn(0.42f, 1.00f)
        val lift = if (!enhanced) 0f else {
            val rise = (dt / minOf(150.0, maxOf(40.0, durMs * 0.42))).toFloat().coerceIn(0f, 1f)
            val smoothRise = rise * rise * (3f - 2f * rise)
            val tier = if (durMs >= 320L) 1f else 0.68f
            smoothRise * tier
        }
        return alpha to lift
    }
    val tail = if (enhanced) lyricWordPostReleaseTail(syntheticWord, nowMs) else 0f
    val tier = if (durMs >= 320L) 0.88f else 0.58f
    return 1.00f to (tail * tier)
}

private fun drawLyricRubyAnnotations(
    canvas: android.graphics.Canvas,
    layout: TextLayoutResult,
    rubySpans: List<LyricRubySpan>,
    paint: android.graphics.Paint,
    baseAlpha: Float,
    fontSizePx: Float,
    gapPx: Float,
    words: List<LyricWord> = emptyList(),
    nowMs: Double? = null,
    enhanced: Boolean = false,
    liftPx: Float = 0f,
) {
    val textLen = layout.layoutInput.text.length
    if (textLen <= 0 || layout.lineCount <= 0) return
    val layoutWidth = layout.size.width.toFloat().coerceAtLeast(1f)
    for (span in rubySpans) {
        if (span.text.isBlank()) continue
        val start = span.startChar.coerceIn(0, textLen - 1)
        val end = (span.endChar - 1).coerceIn(start, textLen - 1)
        val row = layout.getLineForOffset(start)
        val rowEnd = (layout.getLineEnd(row, visibleEnd = true) - 1).coerceIn(start, end)
        val startBox = layout.getBoundingBox(start)
        val endBox = layout.getBoundingBox(rowEnd)
        val halfW = paint.measureText(span.text) * 0.5f
        val rawCenterX = (minOf(startBox.left, endBox.left) + maxOf(startBox.right, endBox.right)) * 0.5f
        val centerX = if (halfW * 2f < layoutWidth) {
            rawCenterX.coerceIn(halfW, layoutWidth - halfW)
        } else {
            layoutWidth * 0.5f
        }
        val (alphaFactor, liftFactor) = if (nowMs != null && words.isNotEmpty()) {
            computeRubyWordHighlight(span, words, nowMs, enhanced)
        } else {
            0.84f to 0f
        }
        paint.alpha = (baseAlpha * alphaFactor * 255f).toInt().coerceIn(0, 255)
        val baselineY = layout.getLineBaseline(row) - fontSizePx * 0.94f - gapPx - liftPx * 0.82f * liftFactor
        canvas.drawText(span.text, centerX, baselineY, paint)
    }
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
            // Key layout on `text` (not `targetLine`) so in-place word-timing upgrades never blank
            // out the cover line when Compose skips relayout for unchanged text/constraints.
            val layoutHolder = remember(text) { mutableStateOf<TextLayoutResult?>(null) }
            val cuesState = remember(layoutHolder.value, words, text) {
                val result = layoutHolder.value
                if (result == null) emptyList() else {
                    val visibleEnd = result.getLineEnd(0, visibleEnd = true).coerceAtMost(text.length)
                    val visibleWords = words.filter { it.startChar < visibleEnd }.map { word ->
                        if (word.endChar <= visibleEnd) word
                        else word.copy(
                            text = text.substring(word.startChar, visibleEnd),
                            endChar = visibleEnd,
                        )
                    }
                    if (visibleWords.isNotEmpty()) result.lyricInkCues(visibleWords) else emptyList()
                }
            }
            val latestCues = rememberUpdatedState(cuesState)
            Text(
                text = text,
                style = style,
                // Keep full alpha=1f on the layout style so Brush-based drawText does NOT
                // multiply brightInk/dimInk by a dimmed style alpha (which previously made
                // swept words ~0.41f and then jumped to 0.94f on allDone).
                color = ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { result -> layoutHolder.value = result },
                modifier = Modifier.drawWithCache {
                    val featherPx = 15.dp.toPx().coerceAtLeast(1f)
                    val dimInk = ink.copy(alpha = 0.44f)
                    val brightInk = ink.copy(alpha = 1.00f)
                    // Reusable unit-width gradients scaled & translated via Matrix = 0 allocs/frame at 120Hz.
                    val ltrGradient = android.graphics.LinearGradient(
                        0f, 0f, 1f, 0f,
                        brightInk.toArgb(), dimInk.toArgb(),
                        android.graphics.Shader.TileMode.CLAMP,
                    )
                    val rtlGradient = android.graphics.LinearGradient(
                        0f, 0f, 1f, 0f,
                        dimInk.toArgb(), brightInk.toArgb(),
                        android.graphics.Shader.TileMode.CLAMP,
                    )
                    val sweepMatrix = android.graphics.Matrix()
                    val ltrBrush = androidx.compose.ui.graphics.ShaderBrush(ltrGradient)
                    val rtlBrush = androidx.compose.ui.graphics.ShaderBrush(rtlGradient)
                    onDrawWithContent {
                        val result = layoutHolder.value ?: return@onDrawWithContent
                        val cues = latestCues.value
                        if (cues.isEmpty()) {
                            drawText(result, color = dimInk)
                            return@onDrawWithContent
                        }
                        val isRtl = result.getParagraphDirection(0) == androidx.compose.ui.text.style.ResolvedTextDirection.Rtl
                        val lineLeft = result.getLineLeft(0).coerceAtLeast(0f)
                        val lineRight = result.getLineRight(0).coerceAtLeast(lineLeft + 1f)
                        val now = exact.value()
                        var litEdge = if (isRtl) lineRight else lineLeft
                        var anyStarted = false
                        var allDone = true
                        var activeWordDurationMs = 300L
                        for (i in cues.indices) {
                            val cue = cues[i]
                            val cov = lyricWordExpressiveCoverage(cue.word, now, cue.onset)
                            if (cov < 1f) allDone = false
                            if (cov <= 0f) continue
                            anyStarted = true
                            if (cov < 1f) activeWordDurationMs = cue.word.durationMs
                            val slice = cue.slices.firstOrNull { it.row == 0 } ?: continue
                            if (isRtl) {
                                val edge = slice.right - slice.width * cov
                                if (edge < litEdge) litEdge = edge
                            } else {
                                val edge = slice.left + slice.width * cov
                                if (edge > litEdge) litEdge = edge
                            }
                        }
                        val dynamicFeather = lyricWordDynamicFeather(featherPx, activeWordDurationMs)
                        if (!anyStarted) {
                            drawText(result, color = dimInk)
                        } else if (allDone) {
                            drawText(result, color = brightInk)
                        } else if (isRtl) {
                            val clampedEdge = litEdge.coerceIn(lineLeft, lineRight)
                            val rem = (clampedEdge - lineLeft).coerceAtLeast(0f)
                            val activeFeather = minOf(dynamicFeather, rem * 1.4f, (lineRight - clampedEdge).coerceAtLeast(0.5f))
                            if (rem <= 0.5f) {
                                drawText(result, color = brightInk)
                            } else {
                                val span = activeFeather.coerceAtLeast(0.5f)
                                sweepMatrix.setScale(span, 1f)
                                sweepMatrix.postTranslate(clampedEdge, 0f)
                                rtlGradient.setLocalMatrix(sweepMatrix)
                                drawText(textLayoutResult = result, brush = rtlBrush, alpha = 1f)
                            }
                        } else {
                            val clampedEdge = litEdge.coerceIn(lineLeft, lineRight)
                            val rem = (lineRight - clampedEdge).coerceAtLeast(0f)
                            // Taper feather smoothly toward 0 near line end so final glyph never pops.
                            val activeFeather = minOf(dynamicFeather, rem * 1.4f, (clampedEdge - lineLeft).coerceAtLeast(0.5f))
                            if (rem <= 0.5f) {
                                drawText(result, color = brightInk)
                            } else {
                                val span = activeFeather.coerceAtLeast(0.5f)
                                sweepMatrix.setScale(span, 1f)
                                sweepMatrix.postTranslate(clampedEdge - span, 0f)
                                ltrGradient.setLocalMatrix(sweepMatrix)
                                drawText(textLayoutResult = result, brush = ltrBrush, alpha = 1f)
                            }
                        }
                    }
                },
            )
        }
    }
}
