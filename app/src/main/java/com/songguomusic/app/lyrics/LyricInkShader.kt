package com.songguomusic.app.lyrics

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.toArgb
import kotlin.math.ceil
import kotlin.math.roundToInt

@RequiresApi(33)
internal fun createLyricInkShader(
    masks: LyricGlyphs,
    cues: List<LyricInkCue>,
    feather: Float,
    warm: Boolean = false,
): LyricInkBackend? {
    val map = LyricInkMap.create(masks.layoutWidth, masks.edges, cues, feather, masks.overhangPadPx) ?: return null
    val timing = Bitmap.createBitmap(map.pixels, map.stride, map.rows, Bitmap.Config.ARGB_8888)
    if (warm) timing.prepareToDraw()
    return ShaderLyricInk(masks, timing, map.originMs, feather)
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
private class ShaderLyricInk(
    masks: LyricGlyphs,
    timing: Bitmap,
    private val origin: Long,
    featherPx: Float,
) : LyricInkBackend {
    private val face = masks.face
    private val faceLeft = masks.left.toFloat()
    private val faceWidth = masks.face.width.toFloat()
    private val faceHeight = masks.face.height.toFloat()
    private val maxWordEndMs = masks.maxWordEndMs
    private val coversAllInk = masks.coversAllInk
    private val rowCount = (masks.edges.size - 1).coerceAtLeast(1)
    private val rowHeight = (faceHeight / rowCount.toFloat()).coerceAtLeast(1f)
    private val swellMarginPx = ceil(rowHeight * 0.055f)
    // Tighten draw bounds to actual glyph + glow + buoyant wave + isotropic swell without clipping halo or ascenders.
    private val maxLiftPx = masks.liftPx.coerceAtLeast(0f)
    private val drawLeft = minOf(
        masks.glow?.let { minOf(faceLeft, faceLeft + masks.glowLeft) } ?: faceLeft,
        faceLeft - swellMarginPx,
    )
    private val drawTop = minOf(
        masks.glow?.let { minOf(0f, masks.glowTop) } ?: 0f,
        -ceil(maxLiftPx * 1.22f) - swellMarginPx,
    )
    private val drawRight = maxOf(
        masks.glow?.let {
            maxOf(faceLeft + faceWidth, faceLeft + masks.glowLeft + it.width * masks.glowScale)
        } ?: (faceLeft + faceWidth),
        faceLeft + faceWidth + swellMarginPx,
    )
    private val drawBottom = maxOf(
        masks.glow?.let { maxOf(faceHeight, masks.glowTop + it.height * masks.glowScale) } ?: faceHeight,
        faceHeight + swellMarginPx,
    )
    private val opaqueInkArgb = masks.color.copy(alpha = 1f).toArgb()
    private val idlePaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        color = opaqueInkArgb
        alpha = (masks.color.alpha * 0.42f * 255f).roundToInt().coerceIn(0, 255)
    }
    private val completedPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        color = opaqueInkArgb
        alpha = (masks.color.alpha * 1.00f * 255f).roundToInt().coerceIn(0, 255)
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
        setFloatUniform("rowHeight", rowHeight)
        setFloatUniform("featherPx", featherPx.coerceAtLeast(1f))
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

// Apple Music Sing + Beautiful Lyrics inspired AGSL word-by-word ink shader:
// - Continuous rolling syllable wave across the entire line with cosine-damped release tail.
// - Sub-word traveling letter ripple across multi-character Latin/English words.
// - Centered isotropic emphasis micro-zoom (+4.2% max on sustained belting notes) with strict cue-boundary isolation.
// - True-tempo velvety light sweep with studio-tuned soft glow & zero aspect-ratio distortion.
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
    uniform float rowHeight;
    uniform float featherPx;
    layout(color) uniform float4 ink;
    uniform float inkAlpha;
    uniform float3 frame;

    float u16(float2 bytes) {
        return dot(floor(bytes * 255.0 + 0.5), float2(256.0, 1.0));
    }

    float wordTailMs(float dur) {
        return (dur <= 105.0) ? 0.0 : (190.0 + 230.0 * smoothstep(105.0, 620.0, dur));
    }

    // Returns float2(liftPx, isotropicSwellRatio) for Apple Music Sing continuous rolling syllable wave.
    float2 computeMotion(float dt, float dur, float maxLift, float vocalGain, float enhanced) {
        if (enhanced <= 0.5 || maxLift <= 0.05 || dt <= 0.0) return float2(0.0);
        float tailMs = wordTailMs(dur);
        if (dt >= dur + tailMs) return float2(0.0);

        // Every syllable rides the wave: rapid (0.44x) -> normal (0.74x) -> held sustain (1.00x).
        float tier = mix(0.44, 0.74, smoothstep(95.0, 240.0, dur));
        tier = mix(tier, 1.00, smoothstep(300.0, 660.0, dur));
        float gainMod = mix(1.0, clamp(vocalGain, 0.86, 1.24), smoothstep(200.0, 540.0, dur));
        float peakLift = maxLift * tier * gainMod;
        // Tactile isotropic micro-emphasis (+4.2% max on sustained belting notes, restrained on quick words).
        float swellCap = 0.042 * smoothstep(280.0, 720.0, dur) * clamp(vocalGain, 0.88, 1.24);
        float handoffFloor = (tailMs <= 1.0) ? 0.0 : mix(0.84, 0.90, smoothstep(140.0, 560.0, dur));

        if (dt < dur) {
            float riseDur = min(165.0, max(42.0, dur * 0.42));
            float rise = smoothstep(0.0, riseDur, dt);
            float innerSettle = smoothstep(0.0, min(180.0, max(28.0, dur * 0.30)), dur - dt);
            float env = rise * mix(handoffFloor, 1.0, innerSettle);
            return float2(peakLift * env, swellCap * env);
        }
        if (tailMs <= 1.0) return float2(0.0);
        float over = clamp((dt - dur) / tailMs, 0.0, 1.0);
        // Cosine ease-in-out landing: zero velocity jerk at release and zero bounce at baseline.
        float settle = 0.5 * (1.0 + cos(3.14159265 * over));
        return float2(peakLift * handoffFloor * settle, swellCap * handoffFloor * settle);
    }

    // Adds a smooth traveling sub-word letter ripple across multi-character words (e.g., English words)
    // while keeping single CJK characters lifting cleanly as one unified typographic glyph.
    float2 rippleMotion(float dt, float dur, float u, float onset, float featherNorm, float maxLift, float vocalGain, float enhanced) {
        if (onset < 0.005 && dur > 140.0 && featherNorm < 0.78) {
            float rippleWeight = smoothstep(140.0, 460.0, dur) * smoothstep(0.78, 0.28, featherNorm);
            float rippleDelay = u * min(dur * 0.44, 210.0) * rippleWeight;
            float localDur = max(65.0, dur - rippleDelay);
            return computeMotion(dt - rippleDelay, localDur, maxLift, vocalGain, enhanced);
        }
        return computeMotion(dt, dur, maxLift, vocalGain, enhanced);
    }

    half4 main(float2 p) {
        float2 mp = clamp(p, float2(0.0), mapLimit);
        float line = floor(clockMap.eval(float2(mp.y, 0.5)).b * 255.0 + 0.5);
        float2 q = float2(mp.x, 1.5 + 3.0 * line);
        float3 cue = clockMap.eval(q).rgb;

        float dt = 0.0;
        float dur = 0.0;
        float3 timing = float3(0.0);
        float3 pos = float3(0.0);
        float u = 0.5;
        float liftPx = 0.0;
        float swell = 0.0;
        if (cue.b > 0.5) {
            dt = frame.x - u16(cue.rg);
            timing = clockMap.eval(q + float2(0.0, 1.0)).rgb;
            pos = clockMap.eval(q + float2(0.0, 2.0)).rgb;
            u = u16(pos.rg) / 65535.0;
            dur = u16(timing.rg);
            float2 mot = rippleMotion(dt, dur, u, timing.b, pos.b, maxLiftPx, frame.y, frame.z);
            liftPx = mot.x;
            swell = mot.y;
        }

        // Multi-line row-seam ascender lookahead covering active, rippling & settling rolling-wave rows.
        float lookAheadPx = maxLiftPx * 1.22 + rowHeight * 0.055;
        if (hasMultiLine > 0.5 && frame.z > 0.5 && lookAheadPx > 0.05 && p.y + lookAheadPx < faceSize.y) {
            float belowRow = floor(clockMap.eval(float2(clamp(p.y + lookAheadPx, 0.0, mapLimit.y), 0.5)).b * 255.0 + 0.5);
            if (belowRow > line + 0.25) {
                float2 nq = float2(mp.x, 1.5 + 3.0 * belowRow);
                float3 ncue = clockMap.eval(nq).rgb;
                if (ncue.b > 0.5) {
                    float ndt = frame.x - u16(ncue.rg);
                    float3 ntiming = clockMap.eval(nq + float2(0.0, 1.0)).rgb;
                    float3 npos = clockMap.eval(nq + float2(0.0, 2.0)).rgb;
                    float nu = u16(npos.rg) / 65535.0;
                    float ndur = u16(ntiming.rg);
                    float2 nmot = rippleMotion(ndt, ndur, nu, ntiming.b, npos.b, maxLiftPx, frame.y, frame.z);
                    if (nmot.x > 0.05 || nmot.y > 0.002) {
                        float nrowMid = (belowRow + 0.5) * rowHeight;
                        float nsampleY = p.y + nmot.x - (p.y - nrowMid) * nmot.y;
                        if (nsampleY >= 0.0 && nsampleY < faceSize.y) {
                            float nsampleRow = floor(clockMap.eval(float2(clamp(nsampleY, 0.0, mapLimit.y), 0.5)).b * 255.0 + 0.5);
                            if (abs(nsampleRow - belowRow) <= 0.25) {
                                float2 nLocal = float2(p.x - glyphLeft, nsampleY);
                                float nAlpha = (nLocal.x >= 0.0 && nLocal.x < faceSize.x) ? glyph.eval(nLocal).a : 0.0;
                                if (nAlpha > 0.01) {
                                    line = belowRow;
                                    q = nq;
                                    cue = ncue;
                                    dt = ndt;
                                    timing = ntiming;
                                    pos = npos;
                                    u = nu;
                                    dur = ndur;
                                    liftPx = nmot.x;
                                    swell = nmot.y;
                                }
                            }
                        }
                    }
                }
            }
        }

        float rowMidY = (line + 0.5) * rowHeight;
        float sampleY = p.y + liftPx - (p.y - rowMidY) * swell;
        float sampleX = p.x;
        float dx = 0.0;
        if (swell > 0.002 && cue.b > 0.5) {
            float cueStart = u16(cue.rg);
            float nextX = min(mp.x + 1.0, mapLimit.x);
            float prevX = max(mp.x - 1.0, 0.0);
            float sameRight = (nextX > mp.x && abs(u16(clockMap.eval(float2(nextX, q.y)).rg) - cueStart) < 0.5) ? 1.0 : 0.0;
            float uRight = u16(clockMap.eval(float2(nextX, q.y + 2.0)).rg) / 65535.0;
            float uLeft = u16(clockMap.eval(float2(prevX, q.y + 2.0)).rg) / 65535.0;
            float dirSign = ((sameRight > 0.5) ? (uRight - u) : (u - uLeft)) >= 0.0 ? 1.0 : -1.0;
            float approxW = min(rowHeight * 1.18, featherPx / max(0.08, pos.b * 0.5));
            dx = clamp(dirSign * (u - 0.5) * approxW * swell, -rowHeight * 0.026, rowHeight * 0.026);
            sampleX = p.x - dx;
        }
        float2 local = float2(sampleX - glyphLeft, sampleY);
        float inBounds = (local.x >= 0.0 && local.x < faceSize.x && sampleY >= 0.0 && sampleY < faceSize.y) ? 1.0 : 0.0;
        if ((liftPx > 0.05 || swell > 0.002) && inBounds > 0.5) {
            float sampleRow = floor(clockMap.eval(float2(clamp(sampleY, 0.0, mapLimit.y), 0.5)).b * 255.0 + 0.5);
            if (abs(sampleRow - line) > 0.25) inBounds = 0.0;
        }
        if (abs(dx) > 0.25 && inBounds > 0.5 && cue.b > 0.5) {
            float3 sampleCue = clockMap.eval(float2(clamp(sampleX, 0.0, mapLimit.x), q.y)).rgb;
            if (sampleCue.b > 0.5 && abs(u16(sampleCue.rg) - u16(cue.rg)) > 0.5) inBounds = 0.0;
        }
        float a = inBounds > 0.5 ? glyph.eval(local).a : 0.0;

        // Apple Music resting translucency (0.42) — always cleanly above inactive surrounding rows.
        float light = 0.42 * a;
        if (cue.b > 0.5) {
            float tailMs = wordTailMs(dur);
            if (dt >= dur) {
                if (frame.z > 0.5 && tailMs > 1.0 && dt < dur + tailMs) {
                    float over = clamp((dt - dur) / tailMs, 0.0, 1.0);
                    float tailDecay = 0.5 * (1.0 + cos(3.14159265 * over));
                    float sustainScale = smoothstep(180.0, 580.0, dur);
                    float b = (haloInvScale > 0.0 && (inBounds > 0.5 || liftPx <= 0.05))
                        ? glow.eval((local - haloOrigin) * haloInvScale).a : 0.0;
                    if (a + b < 0.001) return half4(0.0);
                    float tailAura = 0.32 * clamp(frame.y, 0.85, 1.24) * (0.28 + 0.72 * sustainScale) * tailDecay * b * (1.0 - a);
                    light = 1.00 * a + tailAura;
                } else {
                    if (a < 0.001) return half4(0.0);
                    light = 1.00 * a;
                }
            } else if (dt > 0.0) {
                float attack = smoothstep(0.0, min(155.0, max(24.0, dur * 0.28)), dt);
                float releaseFloor = (tailMs <= 1.0) ? 0.0 : mix(0.45, 0.78, smoothstep(140.0, 560.0, dur));
                float release = mix(releaseFloor, 1.0, smoothstep(0.0, min(240.0, max(28.0, dur * 0.34)), dur - dt));
                float sustainWeight = smoothstep(180.0, 580.0, dur);
                float hold = frame.z * sustainWeight * attack * release;
                float b = (frame.z > 0.5 && haloInvScale > 0.0 && (inBounds > 0.5 || liftPx <= 0.05))
                    ? glow.eval((local - haloOrigin) * haloInvScale).a : 0.0;
                if (a + b < 0.001) return half4(0.0);
                // Faithful-tempo sweep: only whisper margin ease so advancing light locks to true note length.
                float singleBoost = timing.b * 0.28;
                float multiBoost = (timing.b < 0.005) ? (0.055 * smoothstep(380.0, 900.0, dur)) : 0.0;
                float effectiveBoost = max(singleBoost, multiBoost);
                float phase = mix(dt / max(1.0, dur), 1.0, effectiveBoost * attack);
                // Velvety dynamic feather: crisp on rap, smooth Apple Music silk across normal & held notes.
                float featherScale = 0.52 + 0.82 * smoothstep(80.0, 480.0, dur);
                float feather = max(0.00001, min(pos.b * 0.5 * featherScale, min(phase, 1.0 - phase)));
                float lit = smoothstep(0.0, feather, phase - u);
                float waveCrest = 4.0 * lit * (1.0 - lit);
                float crestGlow = frame.z * waveCrest * (0.18 + 0.16 * sustainWeight) * clamp(frame.y, 0.86, 1.24);
                float sustainGlow = 0.56 * clamp(frame.y, 0.82, 1.28) * hold * smoothstep(0.05, 0.65, lit);
                float faceBoost = 0.58 + 0.03 * waveCrest;
                float aura = (crestGlow + sustainGlow) * b * (1.0 - a);
                light += lit * faceBoost * a + aura;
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
