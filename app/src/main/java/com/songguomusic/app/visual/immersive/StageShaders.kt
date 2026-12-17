package com.songguomusic.app.visual.immersive

import com.songguomusic.app.ui.components.PlaybackGlassOptics
import com.songguomusic.app.ui.components.LiquidGlassMaterialOptics

/** Original ES 2 shaders; no vertex texture fetch, extensions, or post-processing framebuffer. */
internal object StageShaders {
    /**
     * Unified Mini material and narrow edge lighting adapted from DemoGlassShader.
     * Glass HQ liquid-glass, pinned 8795d30e2519e7e33b26e19281b9ad26b5eed229,
     * Copyright (c) 2026 Glass HQ, MIT; assets/licenses/Glass-HQ-liquid-glass-MIT.txt.
     * Keep the original shelf face and projection. ES2's bounded nine-tap frost has the
     * same sigma/second moment, but is an approximation of Mini's Skia Gaussian blur.
     */
    val playbackGlassFragment = """
        precision mediump float;
        uniform sampler2D uBackdrop;
        uniform vec3 uCapture;
        uniform float uCardAspect;
        uniform float uProjectedHeightDp;
        uniform float uOpacity;
        uniform float uPlayingAccent;
        uniform vec3 uPlaybackLight;
        uniform vec4 uMaterial; // reserved, dark, opacity, reserved
        uniform vec4 uBlur; // base sigma px, reserved, reserved, density
        uniform vec4 uEdge; // refraction px, depth dp, intensity, stroke dp
        uniform vec2 uDetail; // soft glow dp, dark outline
        varying mediump vec2 vUv;
        float sat(float v) { return clamp(v, 0.0, 1.0); }
        vec3 sat3(vec3 v) { return clamp(v, 0.0, 1.0); }
        vec3 unifiedSurface(vec3 c) { return sat3(c); }
        vec3 frost(vec2 uv, float sigma) {
            if (sigma <= 0.0) return texture2D(uBackdrop, uv).rgb;
            vec2 stepSize = vec2(sigma*1.41421356)/uCapture.xy;
            vec3 c = texture2D(uBackdrop, uv).rgb*0.25;
            c += texture2D(uBackdrop, uv+vec2(stepSize.x,0.0)).rgb*0.125;
            c += texture2D(uBackdrop, uv-vec2(stepSize.x,0.0)).rgb*0.125;
            c += texture2D(uBackdrop, uv+vec2(0.0,stepSize.y)).rgb*0.125;
            c += texture2D(uBackdrop, uv-vec2(0.0,stepSize.y)).rgb*0.125;
            c += texture2D(uBackdrop, uv+stepSize).rgb*0.0625;
            c += texture2D(uBackdrop, uv-stepSize).rgb*0.0625;
            c += texture2D(uBackdrop, uv+vec2(stepSize.x,-stepSize.y)).rgb*0.0625;
            c += texture2D(uBackdrop, uv+vec2(-stepSize.x,stepSize.y)).rgb*0.0625;
            return c;
        }
        void main() {
            vec2 p = (vUv-0.5)*vec2(uCardAspect,1.0);
            vec2 q = abs(p)-vec2(uCardAspect*0.5-0.18,0.320);
            float d = length(max(q,0.0))+min(max(q.x,q.y),0.0)-0.18;
            if (d > 0.0) discard;
            float heightDp = max(uProjectedHeightDp*gl_FragCoord.w,0.001);
            float distanceDp = d*heightDp;
            vec2 outside = max(q,vec2(0.0));
            vec2 n = length(outside)>0.001 ? normalize(outside)*sign(p) :
                (q.x>q.y ? vec2(sign(p.x),0.0) : vec2(0.0,sign(p.y)));
            float aa = max(abs(n.x)+abs(n.y),1.0)/max(uBlur.w,0.001);
            float coverage = sat(0.5-distanceDp/aa);
            float depth = sat(-distanceDp/max(uEdge.y,0.001));
            float edge = (1.0-depth)*(1.0-depth)*(1.0+2.0*depth);
            vec2 uv = (gl_FragCoord.xy-vec2(0.0,uCapture.z))/uCapture.xy;
            uv -= vec2(n.x,-n.y)*edge*uEdge.x/uCapture.xy;
            // One existing nine-tap frost: no second region or extra capture.
            vec3 body = unifiedSurface(frost(uv,uBlur.x));
            float rf = sat(dot(n,vec2(-0.5527708,-0.8333458)));
            float rr = sat(dot(n,vec2(0.5527708,0.8333458)));
            float rimFront = rf*sqrt(rf);
            float rimReturn = rr*sqrt(rr);
            float directional = 0.18+0.82*sat(rimFront+0.46*rimReturn);
            float diffuseDir = 0.10+0.90*sat(rimFront+0.30*rimReturn);
            float stroke = sat((distanceDp+uEdge.w)/aa+0.5)*sat(0.5-distanceDp/aa);
            float specular = directional*stroke;
            specular /= 1.0+0.5*(1.0-specular);
            float softFalloff = 1.0-sat(-distanceDp/max(uDetail.x,0.001));
            float diffuse = 0.18*diffuseDir*softFalloff*softFalloff*coverage;
            float light = sat((specular*(uMaterial.y>0.5 ? 0.82 : 1.0)+diffuse*(uMaterial.y>0.5 ? 0.40 : 1.0))*uEdge.z);
            float wallDepth = max(-distanceDp,0.0);
            float innerWall = smoothstep(0.10,0.55,wallDepth)*(1.0-smoothstep(0.85,1.45,wallDepth));
            float shade = innerWall*(0.22+0.78*pow(max(sat(dot(n,vec2(0.5527708,0.8333458))),0.0001),1.4));
            float outlineAlpha = shade*(uMaterial.y>0.5 ? 0.60 : 0.48)*uMaterial.z*uDetail.y;
            float highlightAlpha = light*uMaterial.z;
            vec3 lightColor = vec3(1.0);
            float a = coverage*uMaterial.z;
            vec3 premultiplied = body*a*(1.0-outlineAlpha);
            a = outlineAlpha+a*(1.0-outlineAlpha);
            premultiplied = lightColor*highlightAlpha+premultiplied*(1.0-highlightAlpha);
            a = highlightAlpha+a*(1.0-highlightAlpha);
            premultiplied = mix(premultiplied,uPlaybackLight*a,sat(uPlayingAccent)*0.06);
            gl_FragColor = vec4(premultiplied,a)*uOpacity;
        }
    """.trimIndent()
    val backgroundVertex = """
        attribute vec3 aPosition;
        attribute vec2 aUv;
        varying mediump vec2 vUv;
        void main() { vUv = aUv; gl_Position = vec4(aPosition.xy * 2.0, 0.999, 1.0); }
    """.trimIndent()

    val backgroundFragment = """
        precision mediump float;
        varying mediump vec2 vUv;
        uniform vec3 uTint;
        uniform float uAspect;
        uniform float uEnergy;
        uniform vec3 uFlowPhase;
        uniform float uShelf;
        uniform float uDetail;
        uniform float uShelfFloor;
        uniform sampler2D uArtwork;
        uniform sampler2D uPreviousArtwork;
        uniform float uArtworkBlend;
        uniform float uHasArtwork;
        vec3 artworkAt(vec2 uv) {
            // Exact endpoints keep the artwork transition intact without reading its
            // zero-weight texture after settling. Interior/extrapolated blends stay mixed.
            if (uArtworkBlend == 1.0) return texture2D(uArtwork, uv).rgb;
            if (uArtworkBlend == 0.0) return texture2D(uPreviousArtwork, uv).rgb;
            return mix(texture2D(uPreviousArtwork, uv).rgb, texture2D(uArtwork, uv).rgb, uArtworkBlend);
        }
        void main() {
            vec2 p = vUv - vec2(0.50, 0.43);
            p.x *= uAspect * 1.35;
            float aura = exp(-dot(p, p) * 8.0);
            vec2 q = (vUv - vec2(0.72, 0.34)) * vec2(uAspect, 1.5);
            float secondary = exp(-dot(q, q) * 9.0);
            vec3 base = uTint * (0.92 + aura * 0.04 + secondary * 0.015);
            // The artwork hue continues below the rail and shared player. Slow, overlapping
            // currents are driven by the same playback-only clock as the point cloud.
            vec2 lower = vec2((vUv.x - 0.5) * uAspect, vUv.y - 0.84);
            float current = sin(lower.x * 4.2 + uFlowPhase.x + sin(vUv.y * 4.6 - uFlowPhase.y) * 0.6);
            float crossing = cos(lower.x * 6.4 - uFlowPhase.z + vUv.y * 3.0);
            float wash = 0.65 + 0.35 * exp(-lower.y * lower.y * 3.2);
            float flowingLight = 0.02 + 0.045 * current + 0.025 * crossing;
            base += uTint * wash * (flowingLight + uEnergy * 0.012);
            float fy = (vUv.y - uShelfFloor) * 16.0;
            float fx = (vUv.x - 0.50) * 3.0;
            float floorLight = exp(-(fy * fy + fx * fx));
            base += uTint * floorLight * uShelf * 0.012;
            float vignette = 1.0 - smoothstep(0.27, 0.88, distance(vUv, vec2(0.5)));
            float grain = fract(sin(dot(gl_FragCoord.xy, vec2(0.0671,0.11369))) * 437.43) - 0.5;
            vec3 shaded = base * (0.98 + vignette * 0.02) * (1.0 - uDetail * 0.08);
            if (uHasArtwork > 0.5) {
                // Reflect only the top/bottom edges of the square into the free space; blur
                // progressively outwards, so there is no second sharp cover or scattered cloud.
                float artY = (vUv.y - 0.08) / max(uAspect * 0.94, 0.2);
                float outside = max(-artY, max(artY - 1.0, 0.0));
                float reflectedY = 1.0 - abs(mod(artY, 2.0) - 1.0);
                float reflectedX = 1.0 - abs(mod((vUv.x - 0.03) / 0.94, 2.0) - 1.0);
                vec2 uv = vec2(reflectedX, reflectedY);
                uv += vec2(sin(uFlowPhase.x) * 0.008, cos(uFlowPhase.y) * 0.006);
                vec3 fill = artworkAt(uv);
                // Diffuse real artwork into the margins; retain a quieter field behind lyrics.
                float margin = smoothstep(0.0, 0.30, outside);
                vec3 optical = fill * mix(0.40, 0.62, margin) + shaded * 0.28;
                shaded = mix(shaded, optical, 0.88);
            }
            // Continuous artwork diffusion without changing the foreground stage geometry.
            gl_FragColor = vec4(shaded + grain / 420.0, 1.0);
        }
    """.trimIndent()

    val particleVertex = """
        uniform mat4 uMvp;
        uniform float uTime;
        uniform vec4 uMusic; // sustained low band, timbre flow, spectral brightness, slow energy
        uniform float uFlowTime; // wrapped phase; continuous fields use integer harmonics
        uniform float uMotion;
        uniform float uArtworkBlend;
        uniform float uPointSize;
        uniform float uOpacity;
        uniform float uStars;
        uniform float uSongProgress;
        uniform vec3 uDrums; // kick pressure, snare cut, sparse hat glints
        uniform float uSnareY;
        uniform float uRippleAge;
        uniform float uRippleStrength;
        uniform float uRippleX;
        uniform float uRippleY;
        uniform float uPreviousRippleAge;
        uniform float uPreviousRippleStrength;
        uniform float uPreviousRippleX;
        uniform float uPreviousRippleY;
        uniform float uAmbient;
        uniform float uLyricLocalY;
        attribute vec3 aPosition;
        attribute vec3 aOldColor;
        attribute vec3 aNewColor;
        attribute float aSeed;
        varying mediump vec4 vColor;

        float depthWave(vec2 p, vec2 origin, float age, float strength) {
            float front = length(p - origin) - age * 3.6;
            return cos(front * 8.0) * exp(-front * front * 5.5) * exp(-age * 6.0) *
                smoothstep(0.0, 0.025, age) * (1.0 - smoothstep(0.18, 0.30, age)) * strength;
        }

        void main() {
            vec3 p = aPosition;
            vec3 c = mix(aOldColor, aNewColor, uArtworkBlend);
            vec3 drums = uDrums * uMotion;
            if (uStars > 0.5) {
                float drift = fract(aPosition.y + uTime * (0.009 + aSeed * 0.007));
                // Reuse a small subset of the existing dust. Hats leave brief light
                // accents without spawning particles or moving the whole atmosphere.
                float dustAccent = drums.z * smoothstep(0.82, 0.98, aSeed);
                float x = aPosition.x + sin(uTime * 0.14 + aSeed * 31.0) * 0.055 +
                    sin(aSeed * 23.0) * dustAccent * 0.012;
                float y = mix(-0.75, -0.12, drift) + dustAccent * 0.014;
                gl_Position = vec4(x, y, 0.0, 1.0);
                gl_PointSize = uPointSize * (0.7 + aSeed * 1.0) * (1.0 + dustAccent * 0.18);
                float fade = smoothstep(0.0, 0.16, drift) * (1.0 - smoothstep(0.80, 1.0, drift));
                vColor = vec4(c, uOpacity * fade * (0.7 + 0.3 * sin(aSeed * 17.0 + uTime * 0.3) + dustAccent * 0.32));
                return;
            }
            float luminance = dot(c, vec3(0.2126,0.7152,0.0722));
            float cover = 1.0 - uStars;
            // Keep the pale ambient field unchanged. Only the foreground sampled colors
            // gain tonal separation and chroma; there is no opaque dark backing plane.
            vec3 chroma = vec3(luminance) + (c - vec3(luminance)) * 1.10;
            vec3 detailed = clamp((chroma - 0.45) * 1.16 + 0.45, 0.0, 1.0);
            c = mix(c, detailed, cover * (1.0 - uAmbient));
            float border = max(abs(p.x), abs(p.y));
            float interior = 1.0 - smoothstep(0.73, 1.27, border);
            vec4 music = clamp(uMusic, 0.0, 1.0) * uMotion;
            // Cohesive rhythm-driven wave field: calm low-frequency swells + clean beat ripples,
            // removing chaotic high-frequency jitter so motion visibly locks onto the song's rhythm.
            float broad = sin(p.x * 1.9 + p.y * 0.9 - uFlowTime);
            float ridge = cos(p.y * 2.4 - p.x * 1.1 + uFlowTime);
            float relief = (luminance - 0.46) * 0.13 + (aSeed - 0.5) * 0.04;
            float bodyWeight = music.x * (0.65 + music.w * 0.35);
            relief += bodyWeight * (broad * 0.085 + 0.045) + ridge * music.y * 0.030;
            // Crisp concentric depth ripples radiate from the artwork center on every real kick hit.
            float hitWave = depthWave(p.xy, vec2(uRippleX, uRippleY), uRippleAge, uRippleStrength);
            float tailWave = depthWave(p.xy, vec2(uPreviousRippleX, uPreviousRippleY), uPreviousRippleAge, uPreviousRippleStrength);
            float kickFold = hitWave + tailWave * 0.65;
            float snareD = (p.y - uSnareY - p.x * 0.14) * 3.4;
            float snareBand = exp(-(snareD * snareD));
            float snareCut = snareBand * drums.y;
            float hatSparkle = smoothstep(0.92, 0.995, aSeed) * drums.z;
            p.z += cover * interior * clamp(relief + kickFold * 0.58 + drums.x * 0.16 +
                snareCut * 0.11 + hatSparkle * 0.03, -0.62, 0.62);
            // Gentle radial breath on kick + restrained melodic sway; no noisy lateral scatter.
            float radialLen = max(length(p.xy), 0.08);
            vec2 radialDir = p.xy / radialLen;
            p.xy += cover * interior * radialDir * (drums.x * 0.022 + kickFold * 0.024);
            vec2 flow = vec2(sin(p.y * 1.8 - uFlowTime), cos(p.x * 1.8 + uFlowTime));
            p.xy += cover * interior * flow * music.y * 0.005;
            // The envelope vanishes at the four edges. The overall square stays composed
            // while its interior has enough depth and flow to be clearly legible in motion.
            // This ring has a lifetime only after a real song-key change. It is deliberately
            // small and returns exactly to the square, without onsets re-triggering it.
            float phase = clamp(uSongProgress, 0.0, 1.0);
            float envelope = step(0.0, uSongProgress) * sin(phase * 3.14159265);
            float radius = length(aPosition.xy);
            float front = radius - (phase * 2.4 - 0.15);
            float ring = cos(front * 9.0) * exp(-front * front / 0.055) * envelope;
            p.xy += cover * aPosition.xy / max(radius, 0.1) * ring * 0.085;
            p.z += cover * ring * 0.42;
            gl_Position = uMvp * vec4(p, 1.0);
            float sizeVariation = mix(0.76, 1.14, aSeed) + luminance * 0.025 +
                cover * interior * (drums.x * 0.12 + max(kickFold, 0.0) * 0.14 + snareBand * drums.y * 0.08 + hatSparkle * 0.22) + ring * cover * 0.06;
            gl_PointSize = clamp(uPointSize * sizeVariation / max(gl_Position.w, 0.1), 1.0, 18.0);
            float shimmer = mix(1.0, 0.82 + 0.035 * sin(aSeed * 53.0 + uTime * 0.08), uStars);
            float density = mix(1.0, 0.58 + aSeed * 0.42, cover);
            // Readability is attached to the local lyric plane, so its dimmed band rotates
            // and moves with the stage instead of remaining a fixed horizontal screen stripe.
            float veilD = (aPosition.y - uLyricLocalY) * 3.1;
            float veil = exp(-(veilD * veilD)) * cover;
            float light = 0.80 + interior * (drums.x * 0.16 + max(kickFold, 0.0) * 0.30 +
                snareBand * drums.y * 0.24 + hatSparkle * 0.34 +
                bodyWeight * 0.08 + music.y * music.z * 0.04);
            c *= (light + max(ring, 0.0) * 0.10) * (1.0 - veil * 0.24);
            float edgeSoftness = mix(1.0, 1.0 - smoothstep(1.16, 1.28, border) * 0.42, cover * (1.0 - uAmbient));
            // The same sampled artwork extends across the viewport as a softer deep field.
            // It remains behind the readable square and never changes the gesture surface.
            vColor = vec4(c, uOpacity * shimmer * density * edgeSoftness);
        }
    """.trimIndent()

    val particleFragment = """
        precision mediump float;
        varying mediump vec4 vColor;
        uniform float uHalo;
        void main() {
            vec2 p = gl_PointCoord * 2.0 - 1.0;
            float distanceSquared = dot(p,p);
            if (distanceSquared > 1.0) discard;
            float alpha = mix(1.0-smoothstep(0.46, 1.0, distanceSquared), exp(-distanceSquared * 3.8), uHalo) * vColor.a;
            gl_FragColor = vec4(vColor.rgb * alpha, alpha);
        }
    """.trimIndent()

    val planeVertex = """
        uniform mat4 uMvp;
        attribute vec3 aPosition;
        attribute vec2 aUv;
        varying mediump vec2 vUv;
        varying mediump float vScreenY;
        void main() {
            vUv = aUv;
            gl_Position = uMvp * vec4(aPosition, 1.0);
            vScreenY = gl_Position.y / gl_Position.w;
        }
    """.trimIndent()

    val textureFragment = """
        precision mediump float;
        uniform sampler2D uTexture;
        uniform vec3 uTint;
        uniform vec2 uTexel;
        uniform float uOpacity;
        uniform float uGlow;
        uniform float uLyricFade;
        uniform float uLyricBottom;
        uniform float uTranslationStart;
        uniform float uTranslationOpacity;
        uniform float uLineProgress;
        uniform float uEmphasis;
        uniform float uCustomText;
        varying mediump vec2 vUv;
        varying mediump float vScreenY;
        void main() {
            vec4 tex = texture2D(uTexture, vUv);
            vec3 ink = mix(uTint, mix(mix(uTint, vec3(1.0), 0.22), uTint, smoothstep(0.12, 0.82, vUv.y)), uLyricFade);
            if (uCustomText > 0.5) ink = uTint;
            float translation = mix(1.0, uTranslationOpacity, smoothstep(uTranslationStart - 0.015, uTranslationStart + 0.015, vUv.y));
            // Only line timestamps are available. A whole-phrase glow carries that
            // timing; there is no horizontal word cursor or sound-driven glyph RGB.
            float phraseLight = clamp(uEmphasis, 0.0, 1.0) * uLyricFade;
            float bottom = 1.0 - uLyricBottom * 2.0;
            float stageFade = smoothstep(bottom, bottom + 0.14, vScreenY) *
                (1.0 - smoothstep(0.75, 0.88, vScreenY));
            float opacity = uOpacity * mix(1.0, stageFade * translation, uLyricFade);
            if (uGlow > 0.5) {
                ink *= 1.0 + phraseLight * 0.18;
                vec2 o = uTexel * 9.0;
                float a = tex.a * 0.18;
                a += texture2D(uTexture, vUv + vec2(o.x,0.0)).a * 0.12;
                a += texture2D(uTexture, vUv - vec2(o.x,0.0)).a * 0.12;
                a += texture2D(uTexture, vUv + vec2(0.0,o.y)).a * 0.12;
                a += texture2D(uTexture, vUv - vec2(0.0,o.y)).a * 0.12;
                a += texture2D(uTexture, vUv + o).a * 0.085;
                a += texture2D(uTexture, vUv - o).a * 0.085;
                a += texture2D(uTexture, vUv + vec2(o.x,-o.y)).a * 0.085;
                a += texture2D(uTexture, vUv + vec2(-o.x,o.y)).a * 0.085;
                gl_FragColor = vec4(ink * a * opacity, a * opacity);
            } else {
                gl_FragColor = vec4(tex.rgb * ink * opacity, tex.a * opacity);
            }
        }
    """.trimIndent()

    val glassVertex = planeVertex

    /* Optical shoulder and directional-light reference:
     * https://github.com/Glass-HQ/liquid-glass/blob/8795d30e2519e7e33b26e19281b9ad26b5eed229/packages/liquid-glass/src/gpu/maps.wgsl
     * MIT License — Copyright (c) 2026 Glass HQ
     *
     * Permission is hereby granted, free of charge, to any person obtaining a copy
     * of this software and associated documentation files (the "Software"), to deal
     * in the Software without restriction, including without limitation the rights
     * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
     * copies of the Software, and to permit persons to whom the Software is
     * furnished to do so, subject to the following conditions:
     *
     * The above copyright notice and this permission notice shall be included in all
     * copies or substantial portions of the Software.
     *
     * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
     * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
     * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
     * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
     * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
     * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
     * SOFTWARE.
     */
    val glassFragment = """
        precision mediump float;
        uniform sampler2D uBackdrop;
        uniform vec3 uCapture;
        uniform vec3 uTint;
        uniform vec3 uPlaybackLight;
        uniform float uOpacity;
        uniform float uProjectedHeightDp;
        uniform float uBlurPx;
        uniform float uRefractionPx;
        uniform float uPlayingAccent;
        uniform float uCardAspect;
        uniform float uMaterialMode;
        varying mediump vec2 vUv;
        // GLES 2 has no AGSL color-space intrinsics. The rail capture is encoded sRGB.
        vec3 glassToLinearSrgb(vec3 rgb) {
            vec3 c = clamp(rgb, 0.0, 1.0);
            vec3 low = c / 12.92;
            vec3 high = pow((c + vec3(0.055)) / 1.055, vec3(2.4));
            return mix(low, high, step(vec3(0.04045), c));
        }
        vec3 glassFromLinearSrgb(vec3 rgb) {
            vec3 c = max(rgb, vec3(0.0));
            vec3 low = c * 12.92;
            vec3 high = 1.055 * pow(c, vec3(1.0 / 2.4)) - vec3(0.055);
            return mix(low, high, step(vec3(0.0031308), c));
        }
        vec3 glassTransmission(vec3 scene, float reflection) {
            // Only the bounded optical rim reflects light; the body preserves its source.
            return clamp(scene + vec3(reflection), 0.0, 1.0);
        }
        void main() {
            vec2 p = (vUv - 0.5) * vec2(uCardAspect, 1.0);
            vec2 q = abs(p) - vec2(uCardAspect * 0.5 - 0.18, 0.320);
            float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - 0.18;
            // Confine emission to the rounded lens; an outer halo on the finite quad
            // would be clipped into visible square corners on a dark background.
            if (d > 0.0) discard;
            float heightDp = max(uProjectedHeightDp * gl_FragCoord.w, 0.001);
            // The physical shoulder follows the projected face, bounded on small lenses.
            float edgeWidth = min(${LiquidGlassMaterialOptics.EdgeDp} / heightDp,
                min(uCardAspect, 1.0) * 0.22);
            float depth = clamp(max(-d, 0.0) / max(edgeWidth, 0.001), 0.0, 1.0);
            float edge = 1.0 - sqrt(max((2.0 - depth) * depth, 0.0));
            vec2 outside = max(q, vec2(0.0));
            vec2 normal = length(outside) > 0.001 ? normalize(outside) * sign(p) :
                (q.x > q.y ? vec2(sign(p.x), 0.0) : vec2(0.0, sign(p.y)));
            vec2 uv = (gl_FragCoord.xy - vec2(0.0, uCapture.z)) / uCapture.xy;
            vec2 texel = 1.0 / uCapture.xy;
            // Texture capture is bottom-up while card UV is top-down. Convert the
            // outline normal and shared physical displacement before inward sampling.
            // The existing uniform is physical pixels; bound its shared dp amount
            // against the projected short side without a new renderer uniform.
            float displacementScale = min(1.0, heightDp * min(uCardAspect, 1.0) * 0.22 /
                ${LiquidGlassMaterialOptics.RefractionDp});
            if (uMaterialMode > 1.5) uv -= vec2(normal.x, -normal.y) *
                edge * texel * uRefractionPx * displacementScale;
            // Nine existing taps approximate the common 6dp blur; this is not Skia's Gaussian.
            vec2 spread = texel * uBlurPx;
            vec3 scene = vec3(0.0);
            if (uMaterialMode > 0.5) {
                // Reuse the existing single rail-band capture and nine taps, not a new FBO.
                scene = texture2D(uBackdrop, uv).rgb * 0.28;
                scene += texture2D(uBackdrop, uv + vec2(spread.x, 0.0)).rgb * 0.12;
                scene += texture2D(uBackdrop, uv - vec2(spread.x, 0.0)).rgb * 0.12;
                scene += texture2D(uBackdrop, uv + vec2(0.0, spread.y)).rgb * 0.12;
                scene += texture2D(uBackdrop, uv - vec2(0.0, spread.y)).rgb * 0.12;
                scene += texture2D(uBackdrop, uv + spread).rgb * 0.06;
                scene += texture2D(uBackdrop, uv - spread).rgb * 0.06;
                scene += texture2D(uBackdrop, uv + vec2(spread.x, -spread.y)).rgb * 0.06;
                scene += texture2D(uBackdrop, uv + vec2(-spread.x, spread.y)).rgb * 0.06;
            }
            // BASIC keeps the same real blurred scene; OFF creates no substitute surface.
            vec3 body = clamp(scene, 0.0, 1.0);
            if (uMaterialMode > 1.5) {
                float pixelDp = uRefractionPx > 0.0 ? ${LiquidGlassMaterialOptics.RefractionDp} / uRefractionPx : 1.0;
                float directional = pow(max(clamp((abs(normal.y) - 0.4713) / 0.5287, 0.0, 1.0), 0.0001), 1.25);
                float diffuseDir = pow(max(clamp((abs(normal.y) - 0.7635) / 0.2365, 0.0, 1.0), 0.0001), 1.25);
                float interior = max(-d, 0.0);
                float specular = directional * (1.0 - smoothstep(0.0,
                    max(${LiquidGlassMaterialOptics.EdgeDp} * 0.05625, pixelDp) / heightDp, interior));
                float diffuse = diffuseDir * 0.18 * pow(1.0 - clamp(interior /
                    (max(${LiquidGlassMaterialOptics.EdgeDp} * 0.28125, pixelDp) / heightDp), 0.0, 1.0), 2.0);
                float reflection = uRefractionPx > 0.0 && edge > 0.0 ? (specular + diffuse) * 0.022 : 0.0;
                body = glassTransmission(scene, reflection);
            }
            float diagonal = clamp((vUv.x * uCardAspect * uCardAspect + vUv.y) /
                (uCardAspect * uCardAspect + 1.0), 0.0, 1.0);
            // Reciprocal clip-W compensates each part of the yawed face's vertical
            // perspective. This is a GLES carrier, not a Compose pixel-equivalence claim.
            float materialRim = 1.0 - smoothstep(0.0, 0.4 / heightDp, -d);
            vec4 rimColor;
            if (diagonal < 0.333333) rimColor = vec4(1.0, 1.0, 1.0, mix(0.32, 0.06, diagonal * 3.0));
            else if (diagonal < 0.666667) rimColor = mix(vec4(1.0, 1.0, 1.0, 0.06),
                vec4(0.0, 0.0, 0.0, 0.25), (diagonal - 0.333333) * 3.0);
            else rimColor = mix(vec4(0.0, 0.0, 0.0, 0.25), vec4(1.0, 1.0, 1.0, 0.18),
                (diagonal - 0.666667) * 3.0);
            if (uMaterialMode > 0.5) {
                // Opposing edge lights match the shared film while preserving OFF exactly.
                if (diagonal < 0.333333) rimColor = vec4(1.0, 1.0, 1.0, mix(0.52, 0.08, diagonal * 3.0));
                else if (diagonal < 0.666667) rimColor = mix(vec4(1.0, 1.0, 1.0, 0.08),
                    vec4(0.0, 0.0, 0.0, 0.12), (diagonal - 0.333333) * 3.0);
                else rimColor = mix(vec4(0.0, 0.0, 0.0, 0.12), vec4(1.0, 1.0, 1.0, 0.42),
                    (diagonal - 0.666667) * 3.0);
            }
            body = mix(body, rimColor.rgb, materialRim * rimColor.a);
            float playbackRim = 1.0 - smoothstep(0.0, ${PlaybackGlassOptics.EdgeWidthDp} * 0.5 / heightDp, -d);
            float edgeAlpha = vUv.y < 0.5 ? mix(${PlaybackGlassOptics.EdgeTopAlpha}, 0.0, vUv.y * 2.0) :
                (vUv.y < 0.8 ? 0.0 : mix(0.0, ${PlaybackGlassOptics.EdgeBottomAlpha}, (vUv.y - 0.8) * 5.0));
            body = mix(body, uPlaybackLight, playbackRim * edgeAlpha);
            // Current-playlist identity stays independent of focus. One bounded,
            // chromatic emphasis uses the shared playback hue instead of a white sheen.
            body = mix(body, uPlaybackLight, clamp(uPlayingAccent, 0.0, 1.0) * 0.06);
            float a = (1.0 - smoothstep(-0.004, 0.0, d)) * uOpacity * step(0.5, uMaterialMode);
            gl_FragColor = vec4(body * a, a);
        }
    """.trimIndent()
}
