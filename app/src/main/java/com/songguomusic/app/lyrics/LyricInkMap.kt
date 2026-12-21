package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricWord
import kotlin.math.roundToInt

/** Trim empty margins only, in layout pixels. Keep a full line height for glyph overhang. */
internal data class LyricMaskSpan(val left: Int, val width: Int)

internal fun lyricMaskSpan(
    fullWidth: Int, left: Float, right: Float, lineHeight: Int, blurRadius: Float,
): LyricMaskSpan {
    val full = LyricMaskSpan(0, fullWidth)
    if (!left.isFinite() || !right.isFinite() || !blurRadius.isFinite() ||
        left < 0f || right <= left || right > fullWidth || lineHeight < 1 || blurRadius < 0f
    ) return full
    val guard = maxOf(lineHeight.toFloat(), 4f * blurRadius + 2f)
    // Keep the row stride aligned even on the ALPHA_8 Canvas path.
    val from = (left - guard).coerceAtLeast(0f).toInt() and -4
    val until = minOf(fullWidth, (kotlin.math.ceil(right + guard).toInt().coerceAtMost(fullWidth) + 3) and -4)
    val width = until - from
    return if (width <= 0 || fullWidth - width < 64) full else LyricMaskSpan(from, width)
}

internal class LyricInkSlice(val row: Int, val left: Float, val right: Float, val rtl: Boolean) {
    val width = right - left

    fun distance(x: Float): Float = (if (rtl) right - x else x - left).coerceIn(0f, width)
}

internal class LyricInkCue(val word: LyricWord, val slices: List<LyricInkSlice>) {
    val width = slices.fold(0f) { width, run -> width + run.width }

    // A linear sweep can spend hundreds of milliseconds on the side-bearing
    // and feather of a sustained glyph. Let the attack light its first strokes,
    // then keep the rest of the travel for the entire note. Never cross a cue.
    val onset = if (slices.size == 1 && word.text.codePointCount(0, word.text.length) == 1 &&
        Character.isLetterOrDigit(word.text.codePointAt(0))
    ) (96f * smoothLight((word.durationMs - 280f) / 460f)).roundToInt() else 0

    fun coverage(positionMs: Double): Float {
        val phase = lyricWordProgress(word, positionMs)
        if (onset == 0 || phase <= 0f || phase >= 1f) return phase
        val attack = smoothLight((positionMs - word.timeMs).toFloat() / minOf(155f, word.durationMs * .28f))
        return phase + (1f - phase) * (onset / 255f) * attack
    }
}

/**
 * 不随播放帧变化的时间纹理。第零行按 y 查排版行，后续每个排版行只占三行像素。
 * 每个横坐标存相对词首、时长、词内距离和羽化宽度。多词并唱无需动态数组或逐词 draw。
 * 16 位毫秒字段无法无损表示时拒绝创建，保留 Canvas 的 Long 时间路径。
 */
internal class LyricInkMap private constructor(
    val originMs: Long,
    val stride: Int,
    val rows: Int,
    val pixels: IntArray,
) {
    companion object {
        private class RowSliceSpan(
            val x0: Int,
            val x1: Int,
            val attack: Int,
            val length: Int,
            val leftDist: Int,
            val rightDist: Int,
        )

        fun create(
            width: Int,
            lineEdges: IntArray,
            cues: List<LyricInkCue>,
            featherPx: Float,
            overhangPadPx: Int = 0,
        ): LyricInkMap? {
            val rowCount = lineEdges.size - 1
            if (rowCount !in 1..255 || width <= 0 || cues.isEmpty()) return null
            val origin = cues.minOf { it.word.timeMs }
            val stride = maxOf(width, lineEdges.last())
            if (stride > 4096 || stride * rowCount > 262_144) return null
            val rows = rowCount * 3 + 1
            val pixels = IntArray(stride * rows) { -0x1000000 }
            for (row in 0 until rowCount) {
                pixels.fill(-0x1000000 or row, lineEdges[row], lineEdges[row + 1])
            }
            val pad = overhangPadPx.coerceAtLeast(0)
            val rowSpans = if (pad > 0) Array(rowCount) { ArrayList<RowSliceSpan>() } else null
            for (cue in cues) {
                val start = cue.word.timeMs - origin
                val duration = cue.word.durationMs
                if (start !in 0..65535L || duration !in 0..65535L || cue.width <= 0f) return null
                val attack = pack(start.toInt(), 255)
                val length = pack(duration.toInt(), cue.onset)
                val feather = ((featherPx / cue.width).coerceAtMost(.42f) * 510f).roundToInt().coerceIn(1, 255)
                var offset = 0f
                for (run in cue.slices) {
                    val index = (1 + 3 * run.row) * stride
                    val x0 = run.left.roundToInt().coerceIn(0, width)
                    val x1 = run.right.roundToInt().coerceIn(x0, width)
                    pixels.fill(attack, index + x0, index + x1)
                    pixels.fill(length, index + stride + x0, index + stride + x1)
                    for (x in x0 until x1) {
                        val distance = (offset + run.distance(x + .5f)) / cue.width
                        pixels[index + 2 * stride + x] = pack(
                            (distance * 65535f).roundToInt().coerceIn(0, 65535), feather,
                        )
                    }
                    if (rowSpans != null && run.row in 0 until rowCount && x1 > x0) {
                        val startFrac = (offset / cue.width).coerceIn(0f, 1f)
                        val endFrac = ((offset + run.width) / cue.width).coerceIn(0f, 1f)
                        val startPacked = pack((startFrac * 65535f).roundToInt().coerceIn(0, 65535), feather)
                        val endPacked = pack((endFrac * 65535f).roundToInt().coerceIn(0, 65535), feather)
                        rowSpans[run.row].add(
                            RowSliceSpan(
                                x0 = x0,
                                x1 = x1,
                                attack = attack,
                                length = length,
                                leftDist = if (run.rtl) endPacked else startPacked,
                                rightDist = if (run.rtl) startPacked else endPacked,
                            ),
                        )
                    }
                    offset += run.width
                }
            }
            if (rowSpans != null) {
                for (row in 0 until rowCount) {
                    val spans = rowSpans[row]
                    if (spans.isEmpty()) continue
                    spans.sortBy { it.x0 }
                    val index = (1 + 3 * row) * stride
                    for (i in spans.indices) {
                        val current = spans[i]
                        val prevRight = if (i == 0) 0 else spans[i - 1].x1
                        val leftGap = (current.x0 - prevRight).coerceAtLeast(0)
                        val padLeft = if (i == 0) minOf(pad, leftGap) else minOf(pad, leftGap / 2)
                        for (x in (current.x0 - padLeft) until current.x0) {
                            if ((pixels[index + x] and 255) == 0) {
                                pixels[index + x] = current.attack
                                pixels[index + stride + x] = current.length
                                pixels[index + 2 * stride + x] = current.leftDist
                            }
                        }
                        val nextLeft = if (i == spans.lastIndex) width else spans[i + 1].x0
                        val rightGap = (nextLeft - current.x1).coerceAtLeast(0)
                        val padRight = if (i == spans.lastIndex) minOf(pad, rightGap) else minOf(pad, rightGap - rightGap / 2)
                        for (x in current.x1 until (current.x1 + padRight)) {
                            if ((pixels[index + x] and 255) == 0) {
                                pixels[index + x] = current.attack
                                pixels[index + stride + x] = current.length
                                pixels[index + 2 * stride + x] = current.rightDist
                            }
                        }
                    }
                }
            }
            return LyricInkMap(origin, stride, rows, pixels)
        }

        private fun pack(high: Int, low: Int): Int = -0x1000000 or (high shl 8) or low
    }
}

internal fun lyricVocalGain(gain: Float): Float = if (gain.isFinite()) gain.coerceIn(.72f, 1.24f) else 1f

private fun smoothLight(value: Float): Float {
    val t = value.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

internal const val LYRIC_REST_LIGHT = .79f

internal fun lyricLineBlend(weight: Float, light: Float): Float =
    1f - weight.coerceIn(0f, 1f) * (1f - light.coerceIn(0f, 1f))

internal fun lyricLineLight(now: Double, start: Long, end: Long?, gain: Float): Float {
    val elapsed = (now - start).toFloat()
    val duration = if (end == null || end <= start) Float.POSITIVE_INFINITY else (end - start).toFloat()
    val attack = smoothLight(elapsed / minOf(215f, duration * .30f))
    val release = smoothLight((duration - elapsed) / minOf(310f, duration * .34f))
    val strength = (.18f + .14f * (lyricVocalGain(gain) - 1f)).coerceIn(.13f, .21f)
    return LYRIC_REST_LIGHT + strength * attack * release
}

internal fun lyricWordProgress(word: LyricWord, positionMs: Double): Float = when {
    positionMs < word.timeMs -> 0f
    word.durationMs == 0L -> 1f
    else -> ((positionMs - word.timeMs) / word.durationMs).coerceIn(0.0, 1.0).toFloat()
}

internal fun lyricWordFeatherWidth(width: Float, sungWidth: Float, maximum: Float): Float =
    minOf(maximum, sungWidth, width - sungWidth, width * .42f).coerceAtLeast(0f)

/** 与 AGSL 同一包络。快音节仅扫光，长音有连续的起亮、持音和收光。 */
internal fun lyricWordHaloStrength(word: LyricWord, positionMs: Double): Float {
    val dt = (positionMs - word.timeMs).toFloat()
    val length = word.durationMs.toFloat()
    if (dt <= 0f || dt >= length || length <= 160f) return 0f
    val attack = smoothLight(dt / minOf(155f, length * .28f))
    val release = smoothLight((length - dt) / minOf(300f, length * .38f))
    return attack * release * smoothLight((length - 160f) / 460f)
}

/**
 * Apple Music-style rolling-wave post-release settle window (ms).
 * Normal sung syllables get a graceful ~220 ms wave settle so adjacent words ripple continuously;
 * sustained notes extend smoothly up to 420 ms, while ultra-rapid rap (<=105 ms) stays razor crisp.
 */
internal fun lyricWordTailMs(durationMs: Long): Float =
    if (durationMs <= 105L) 0f else 190f + 230f * smoothLight((durationMs - 105f) / 515f)

/** Dynamic sweep feather: crisp on rapid rap syllables, velvety Apple Music liquid sweep on sustains. */
internal fun lyricWordDynamicFeather(baseFeatherPx: Float, durationMs: Long): Float =
    baseFeatherPx * (0.52f + 0.82f * smoothLight((durationMs - 80f) / 400f))

/**
 * Faithful-tempo phrasing sweep shared by AGSL, Canvas fallback, and Cover single-line preview.
 * Keeps a whisper margin-clear ease (~10% on single CJK sustains, ~5% on long multi-char words)
 * so the advancing light wave tracks the exact real duration of every note.
 */
internal fun lyricWordExpressiveCoverage(
    word: LyricWord,
    positionMs: Double,
    singleGlyphOnset: Int = 0,
): Float {
    val phase = lyricWordProgress(word, positionMs)
    if (phase <= 0f || phase >= 1f) return phase
    val attack = smoothLight((positionMs - word.timeMs).toFloat() / minOf(155f, word.durationMs * .28f))
    val boost = if (singleGlyphOnset > 0) {
        (singleGlyphOnset / 255f) * 0.28f
    } else if (word.durationMs > 380L) {
        0.055f * smoothLight((word.durationMs - 380f) / 520f)
    } else {
        0f
    }
    return if (boost <= 0f) phase else phase + (1f - phase) * boost * attack
}

/** Smooth cosine-damped post-release settle envelope after a syllable finishes singing (0..1). */
internal fun lyricWordPostReleaseTail(word: LyricWord, positionMs: Double): Float {
    val tail = lyricWordTailMs(word.durationMs)
    if (tail <= 1f) return 0f
    val over = (positionMs - (word.timeMs + word.durationMs)).toFloat()
    if (over < 0f || over >= tail) return 0f
    return (0.5 * (1.0 + kotlin.math.cos(Math.PI * (over / tail)))).toFloat().coerceIn(0f, 1f)
}
