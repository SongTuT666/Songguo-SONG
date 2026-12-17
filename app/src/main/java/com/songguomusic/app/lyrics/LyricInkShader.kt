package com.songguomusic.app.lyrics

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.toArgb
import kotlin.math.roundToInt

@RequiresApi(33)
internal fun createLyricInkShader(
    masks: LyricGlyphs,
    cues: List<LyricInkCue>,
    feather: Float,
    warm: Boolean = false,
): LyricInkBackend? {
    val map = LyricInkMap.create(masks.layoutWidth, masks.edges, cues, feather) ?: return null
    val timing = Bitmap.createBitmap(map.pixels, map.stride, map.rows, Bitmap.Config.ARGB_8888)
    if (warm) timing.prepareToDraw()
    return ShaderLyricInk(masks, timing, map.originMs)
}

@RequiresApi(33)
private fun Bitmap.buffer(linear: Boolean) = BitmapShader(this, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
    setFilterMode(if (linear) BitmapShader.FILTER_MODE_LINEAR else BitmapShader.FILTER_MODE_NEAREST)
}

/** 每个同时激活的行独占一个程序。离开时解绑三张纹理，池中不留歌词像素。 */
@RequiresApi(33)
private object LyricProgramPool {
    private val idle = ArrayDeque<RuntimeShader>(3)
    internal val empty = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).buffer(false)

    fun acquire(): RuntimeShader = idle.removeLastOrNull() ?: RuntimeShader(LYRIC_INK_AGSL)

    fun release(program: RuntimeShader) {
        if (idle.size >= 3) return
        try {
            program.setInputBuffer("glyph", empty)
            program.setInputBuffer("glow", empty)
            program.setInputBuffer("clockMap", empty)
            idle.addLast(program)
        } catch (_: RuntimeException) {
            // 不保留解绑失败的实例，交给系统回收。
        }
    }
}

@RequiresApi(33)
private class ShaderLyricInk(masks: LyricGlyphs, timing: Bitmap, private val origin: Long) : LyricInkBackend {
    private val face = masks.face
    private val faceLeft = masks.left.toFloat()
    private val faceWidth = masks.face.width.toFloat()
    private val faceHeight = masks.face.height.toFloat()
    private val maxWordEndMs = masks.maxWordEndMs
    private val coversAllInk = masks.coversAllInk
    // Tighten draw bounds to actual glyph + glow extent: eliminates wasted full-width
    // fragment shading on short lines AND avoids clipping the 3dp soft halo or upward micro-lift.
    private val maxLiftPx = masks.liftPx.coerceAtLeast(0f)
    private val drawLeft = masks.glow?.let { minOf(faceLeft, faceLeft + masks.glowLeft) } ?: faceLeft
    private val drawTop = minOf(
        masks.glow?.let { minOf(0f, masks.glowTop) } ?: 0f,
        -kotlin.math.ceil(maxLiftPx),
    )
    private val drawRight = masks.glow?.let {
        maxOf(faceLeft + faceWidth, faceLeft + masks.glowLeft + it.width * masks.glowScale)
    } ?: (faceLeft + faceWidth)
    private val drawBottom = masks.glow?.let {
        maxOf(faceHeight, masks.glowTop + it.height * masks.glowScale)
    } ?: faceHeight
    private val opaqueInkArgb = masks.color.copy(alpha = 1f).toArgb()
    private val idlePaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        color = opaqueInkArgb
        alpha = (masks.color.alpha * 0.56f * 255f).roundToInt().coerceIn(0, 255)
    }
    private val completedPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        color = opaqueInkArgb
        alpha = (masks.color.alpha * 0.96f * 255f).roundToInt().coerceIn(0, 255)
    }
    private val program = LyricProgramPool.acquire().apply {
        setColorUniform("ink", opaqueInkArgb)
        setFloatUniform("inkAlpha", masks.color.alpha)
        setInputBuffer("glyph", masks.face.buffer(true))
        setInputBuffer("glow", masks.glow?.buffer(true) ?: LyricProgramPool.empty)
        setInputBuffer("clockMap", timing.buffer(false))
        setFloatUniform("glyphLeft", faceLeft)
        setFloatUniform("faceSize", faceWidth, faceHeight)
        setFloatUniform("mapLimit", (masks.layoutWidth - 1).coerceAtLeast(0).toFloat(), (faceHeight - 1f).coerceAtLeast(0f))
        setFloatUniform("haloOrigin", masks.glowLeft, masks.glowTop)
        setFloatUniform("haloInvScale", if (masks.glow != null) 1f / masks.glowScale else 0f)
        setFloatUniform("maxLiftPx", maxLiftPx)
        setFloatUniform("hasMultiLine", if (masks.edges.size > 2) 1f else 0f)
    }
    private val paint = Paint().apply { shader = program }

    override fun draw(canvas: Canvas, now: Double, gain: Float, enhanced: Boolean) {
        if (now < origin) {
            canvas.drawBitmap(face, faceLeft, 0f, idlePaint)
            return
        }
        if (coversAllInk && now >= maxWordEndMs) {
            canvas.drawBitmap(face, faceLeft, 0f, completedPaint)
            return
        }
        program.setFloatUniform("frame", (now - origin).toFloat(), gain, if (enhanced) 1f else 0f)
        // Keep timing in layout coordinates, including subpixel scaling during focus changes.
        canvas.drawRect(drawLeft, drawTop, drawRight, drawBottom, paint)
    }

    override fun release() {
        paint.shader = null
        LyricProgramPool.release(program)
    }
}

// 时钟和字形只查本像素对应的词，实际并唱词数不会增加着色器循环或绘制次数。
// 纯数据纹理用 setInputBuffer 读取，避免色彩空间转换破坏打包时间。
internal const val LYRIC_INK_AGSL = """
    uniform shader glyph;
    uniform shader glow;
    uniform shader clockMap;
    uniform float2 haloOrigin;
    uniform float haloInvScale;
    uniform float glyphLeft;
    uniform float2 faceSize;
    uniform float2 mapLimit;
    uniform float maxLiftPx;
    uniform float hasMultiLine;
    layout(color) uniform float4 ink;
    uniform float inkAlpha;
    uniform float3 frame;

    float u16(float2 bytes) {
        return dot(floor(bytes * 255.0 + 0.5), float2(256.0, 1.0));
    }

    half4 main(float2 p) {
        float2 mp = clamp(p, float2(0.0), mapLimit);
        float line = floor(clockMap.eval(float2(mp.y, 0.5)).b * 255.0 + 0.5);
        float2 q = float2(mp.x, 1.5 + 3.0 * line);
        float3 cue = clockMap.eval(q).rgb;

        float dt = 0.0;
        float dur = 0.0;
        float3 timing = float3(0.0);
        float liftPx = 0.0;
        if (cue.b > 0.5) {
            dt = frame.x - u16(cue.rg);
            timing = clockMap.eval(q + float2(0.0, 1.0)).rgb;
            dur = u16(timing.rg);
            if (frame.z > 0.5 && maxLiftPx > 0.05 && dt > 0.0 && dt < dur) {
                float liftDur = smoothstep(105.0, 320.0, dur);
                float liftRise = smoothstep(0.0, min(145.0, dur * 0.32), dt);
                float liftSettle = smoothstep(0.0, min(260.0, dur * 0.42), dur - dt);
                float sustainBoost = 0.58 + 0.42 * smoothstep(260.0, 720.0, dur) * clamp(frame.y, 0.85, 1.35);
                liftPx = maxLiftPx * liftDur * liftRise * liftSettle * sustainBoost;
            }
        }

        // If a wrapped row immediately below (nextLine > line) is actively lifted across the row
        // seam into this pixel, switch to sampling that lifted ascender sliver instead of clipping it.
        if (hasMultiLine > 0.5 && frame.z > 0.5 && maxLiftPx > 0.05 && p.y + maxLiftPx < faceSize.y) {
            float belowRow = floor(clockMap.eval(float2(clamp(p.y + maxLiftPx, 0.0, mapLimit.y), 0.5)).b * 255.0 + 0.5);
            if (belowRow > line + 0.25) {
                float2 nq = float2(mp.x, 1.5 + 3.0 * belowRow);
                float3 ncue = clockMap.eval(nq).rgb;
                if (ncue.b > 0.5) {
                    float ndt = frame.x - u16(ncue.rg);
                    float3 ntiming = clockMap.eval(nq + float2(0.0, 1.0)).rgb;
                    float ndur = u16(ntiming.rg);
                    if (ndt > 0.0 && ndt < ndur) {
                        float nlDur = smoothstep(105.0, 320.0, ndur);
                        float nlRise = smoothstep(0.0, min(145.0, ndur * 0.32), ndt);
                        float nlSettle = smoothstep(0.0, min(260.0, ndur * 0.42), ndur - ndt);
                        float nlBoost = 0.58 + 0.42 * smoothstep(260.0, 720.0, ndur) * clamp(frame.y, 0.85, 1.35);
                        float nlift = maxLiftPx * nlDur * nlRise * nlSettle * nlBoost;
                        float nsampleY = p.y + nlift;
                        if (nsampleY < faceSize.y) {
                            float nsampleRow = floor(clockMap.eval(float2(clamp(nsampleY, 0.0, mapLimit.y), 0.5)).b * 255.0 + 0.5);
                            if (abs(nsampleRow - belowRow) <= 0.25) {
                                float2 nLocal = float2(p.x - glyphLeft, nsampleY);
                                float nAlpha = (nLocal.x >= 0.0 && nLocal.x < faceSize.x && nsampleY >= 0.0 && nsampleY < faceSize.y)
                                    ? glyph.eval(nLocal).a : 0.0;
                                if (nAlpha > 0.01) {
                                    line = belowRow;
                                    q = nq;
                                    cue = ncue;
                                    dt = ndt;
                                    timing = ntiming;
                                    dur = ndur;
                                    liftPx = nlift;
                                }
                            }
                        }
                    }
                }
            }
        }

        float sampleY = p.y + liftPx;
        float2 local = float2(p.x - glyphLeft, sampleY);
        float inBounds = (local.x >= 0.0 && local.x < faceSize.x && sampleY >= 0.0 && sampleY < faceSize.y) ? 1.0 : 0.0;
        if (liftPx > 0.05 && inBounds > 0.5) {
            float sampleRow = floor(clockMap.eval(float2(clamp(sampleY, 0.0, mapLimit.y), 0.5)).b * 255.0 + 0.5);
            if (abs(sampleRow - line) > 0.25) inBounds = 0.0;
        }
        float a = inBounds > 0.5 ? glyph.eval(local).a : 0.0;

        float light = 0.56 * a;
        if (cue.b > 0.5) {
            if (dt >= dur) {
                if (a < 0.001) return half4(0.0);
                light = 0.96 * a;
            } else if (dt > 0.0) {
                float attack = smoothstep(0.0, min(155.0, dur * 0.28), dt);
                float release = smoothstep(0.0, min(300.0, dur * 0.38), dur - dt);
                float hold = frame.z * smoothstep(160.0, 620.0, dur) * attack * release;
                float b = (hold > 0.0001 && haloInvScale > 0.0 && (inBounds > 0.5 || liftPx <= 0.05))
                    ? glow.eval((local - haloOrigin) * haloInvScale).a : 0.0;
                if (a + b < 0.001) return half4(0.0);
                float3 pos = clockMap.eval(q + float2(0.0, 2.0)).rgb;
                float phase = mix(dt / max(1.0, dur), 1.0, timing.b * attack);
                float feather = max(0.00001, min(pos.b * 0.5, min(phase, 1.0 - phase)));
                float lit = smoothstep(0.0, feather, phase - u16(pos.rg) / 65535.0);
                // 8 位量化后前缘仍由时间控制，调光从已经亮起的字面内部开始。
                float faceLight = 0.40 + 0.16 * (frame.y - 1.0) * hold * smoothstep(0.08, 0.72, lit);
                float aura = 0.49 * frame.y * hold * b * (1.0 - a);
                light += lit * (faceLight * a + aura);
            } else {
                if (a < 0.001) return half4(0.0);
            }
        } else {
            if (a < 0.001) return half4(0.0);
        }
        float alpha = inkAlpha * clamp(light, 0.0, 1.0);
        return half4(ink.rgb * alpha, alpha);
    }
"""
