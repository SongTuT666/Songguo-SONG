package com.songguomusic.app.ui.components

import com.songguomusic.app.ui.glass.GlassRenderRole

/** Glass HQ optics, pinned 8795d30; notices are bundled in assets/licenses. */
internal object DemoGlassShader {
    const val Source = """
// Port of Glass HQ Liquid Glass: maps.wgsl + dom/index.ts at
// 8795d30e2519e7e33b26e19281b9ad26b5eed229. MIT, Copyright (c) 2026 Glass HQ.
// Keep research/upstream/LICENSE with distributions containing this port.
// Android 13+ RuntimeShader. All scene shader coordinates are physical pixels.
// The three input shaders contain BACKGROUND ONLY, excluding this glass and UI.
uniform shader background;

uniform float useSegments;
uniform float cornerReach;
uniform int segmentCount;
uniform float4 segments[128];
uniform float useGroupBounds;
uniform float4 segmentGroupBounds[16];
uniform float2 straightEdges;   // host-proven unique straight-edge candidates
uniform float4 lastStraightSegment;

uniform float2 origin;          // shape top-left, physical pixels
uniform float2 size;            // shape width/height, CSS-equivalent dp units
uniform float density;          // physical pixels per CSS-equivalent dp
uniform float refraction;       // 60 dp by default, webpage's refraction property
uniform float regular;          // 0 clear; 1 regular
uniform float dark;             // 0 light; 1 dark
uniform float opacity;          // 1 in normal use
uniform float edgeDepth;
uniform float highlightIntensity;
uniform float highlightWidth;
uniform float softGlow;
uniform float darkOutline;
uniform float2 bufferSize;
uniform float tintEnabled;      // 0 untinted, 1 tinted
uniform float3 tint;            // normalized sRGB pigment
uniform float bodySoftening;    // opt-in neutral midtone scattering; never supplies coverage




float sat(float x) { return clamp(x, 0.0, 1.0); }
float3 sat3(float3 x) { return clamp(x, float3(0.0), float3(1.0)); }

// Same operations as the full scan, including projection-rounding residues.
float3 straightSegmentField(float2 point, float2 p, float4 segment) {
    float2 edge = segment.zw - segment.xy;
    float2 nearest = segment.xy + edge * sat(dot(p - segment.xy, edge) / max(dot(edge, edge), 1e-12));
    float2 delta = p - nearest;
    float distance2 = dot(delta, delta);
    float2 outward = float2(edge.y, -edge.x);
    float direction = dot(delta, outward) >= 0.0 ? 1.0 : -1.0;
    float distance = sqrt(distance2);
    float2 normal = distance > 0.00001 ? delta * direction / distance : normalize(outward);
    normal = float2(normal.x, -normal.y) * sign(point);
    return float3(distance * direction, normal);
}

// Conservative lower bound on the unchanged computed nearest-point distances.
// Host boxes enclose a + (b-a)*t (including endpoint reconstruction rounding).
bool groupMayImprove(float2 p, float4 box, float bestDistance2) {
    float2 gap = max(max(box.xy - p, p - box.zw), float2(0.0));
    float raw = dot(gap, gap);
    // Invalid/unsupported arithmetic always retains the original segment work.
    if (!(raw >= 0.0 && raw <= 1000000000000.0)) { return true; }
    float lower = max(0.0, raw - max(1e-12, raw * 0.000003814697265625));
    return !(lower > bestDistance2);
}

// Exact Lisse quadrant segments; dynamic geometry stays on the GPU, with no CPU bitmap maps.
float3 shape(float2 point) {
    if (useSegments > 0.5) {
        float2 p = float2(abs(point.x), -abs(point.y)) + size * 0.5;
        // A straight segment can be uniquely nearest without visiting the rounded
        // corner. The host proves the other segments stay beyond its endpoint;
        // strict gaps plus a float margin keep ambiguous pixels on the full scan.
        // Evaluate the winning segment with the original arithmetic below, since
        // simplifying an axis-aligned distance would lose its rounding residue.
        float margin = max(0.0005, max(size.x, size.y) * 0.000003814697265625);
        float4 first = segments[0];
        if (straightEdges.x > 0.5 && p.x >= first.x && p.x <= first.z
                && abs(p.y - first.y) + margin < first.z - p.x) {
            return straightSegmentField(point, p, first);
        } else if (straightEdges.y > 0.5) {
            // AGSL array indices must be constants or loop indices. The host
            // uploads this exact last segment together with the geometry.
            float4 last = lastStraightSegment;
            if (p.y >= last.y && p.y <= last.w
                    && abs(p.x - last.x) + margin < p.y - last.y) {
                return straightSegmentField(point, p, last);
            }
        }
        float distance2 = 1e20;
        float2 delta = float2(0.0);
        float2 outward = float2(0.0, -1.0);
        // Constant group indices and original loop-index segment accesses are AGSL legal.
        // The first/last straight shortcuts and all winning-field arithmetic stay unchanged.
        bool canPruneGroups = useGroupBounds > 0.5
            && p.x >= -65536.0 && p.x <= 65536.0 && p.y >= -65536.0 && p.y <= 65536.0;
        if (canPruneGroups) {
            if (segmentCount > 0 && groupMayImprove(p, segmentGroupBounds[0], distance2)) {
            for (int i = 0; i < 8; i++) {
                // The count is uniform across the lens; inactive segments cannot affect the field.
                if (i >= segmentCount) { break; }
                {
                    float4 segment = segments[i];
                    float2 edge = segment.zw - segment.xy;
                    float2 nearest = segment.xy + edge * sat(dot(p - segment.xy, edge) / max(dot(edge, edge), 1e-12));
                    float2 v = p - nearest;
                    float d2 = dot(v, v);
                    if (d2 < distance2) {
                        distance2 = d2;
                        delta = v;
                        // Its positive length cannot change the inward/outward sign.
                        // Keep the winning edge unnormalized: the distance gradient
                        // supplies the normal except exactly on the outline. This
                        // avoids normalizing every improving candidate per fragment.
                        outward = float2(edge.y, -edge.x);
                    }
                }
            }
            }
            if (segmentCount > 8 && groupMayImprove(p, segmentGroupBounds[1], distance2)) {
            for (int i = 8; i < 16; i++) {
                // The count is uniform across the lens; inactive segments cannot affect the field.
                if (i >= segmentCount) { break; }
                {
                    float4 segment = segments[i];
                    float2 edge = segment.zw - segment.xy;
                    float2 nearest = segment.xy + edge * sat(dot(p - segment.xy, edge) / max(dot(edge, edge), 1e-12));
                    float2 v = p - nearest;
                    float d2 = dot(v, v);
                    if (d2 < distance2) {
                        distance2 = d2;
                        delta = v;
                        // Its positive length cannot change the inward/outward sign.
                        // Keep the winning edge unnormalized: the distance gradient
                        // supplies the normal except exactly on the outline. This
                        // avoids normalizing every improving candidate per fragment.
                        outward = float2(edge.y, -edge.x);
                    }
                }
            }
            }
            if (segmentCount > 16 && groupMayImprove(p, segmentGroupBounds[2], distance2)) {
            for (int i = 16; i < 24; i++) {
                // The count is uniform across the lens; inactive segments cannot affect the field.
                if (i >= segmentCount) { break; }
                {
                    float4 segment = segments[i];
                    float2 edge = segment.zw - segment.xy;
                    float2 nearest = segment.xy + edge * sat(dot(p - segment.xy, edge) / max(dot(edge, edge), 1e-12));
                    float2 v = p - nearest;
                    float d2 = dot(v, v);
                    if (d2 < distance2) {
                        distance2 = d2;
                        delta = v;
                        // Its positive length cannot change the inward/outward sign.
                        // Keep the winning edge unnormalized: the distance gradient
                        // supplies the normal except exactly on the outline. This
                        // avoids normalizing every improving candidate per fragment.
                        outward = float2(edge.y, -edge.x);
                    }
                }
            }
            }
            if (segmentCount > 24 && groupMayImprove(p, segmentGroupBounds[3], distance2)) {
            for (int i = 24; i < 32; i++) {
                // The count is uniform across the lens; inactive segments cannot affect the field.
                if (i >= segmentCount) { break; }
                {
                    float4 segment = segments[i];
                    float2 edge = segment.zw - segment.xy;
                    float2 nearest = segment.xy + edge * sat(dot(p - segment.xy, edge) / max(dot(edge, edge), 1e-12));
                    float2 v = p - nearest;
                    float d2 = dot(v, v);
                    if (d2 < distance2) {
                        distance2 = d2;
                        delta = v;
                        // Its positive length cannot change the inward/outward sign.
                        // Keep the winning edge unnormalized: the distance gradient
                        // supplies the normal except exactly on the outline. This
                        // avoids normalizing every improving candidate per fragment.
                        outward = float2(edge.y, -edge.x);
                    }
                }
            }
            }
            if (segmentCount > 32 && groupMayImprove(p, segmentGroupBounds[4], distance2)) {
            for (int i = 32; i < 40; i++) {
                // The count is uniform across the lens; inactive segments cannot affect the field.
                if (i >= segmentCount) { break; }
                {
                    float4 segment = segments[i];
                    float2 edge = segment.zw - segment.xy;
                    float2 nearest = segment.xy + edge * sat(dot(p - segment.xy, edge) / max(dot(edge, edge), 1e-12));
                    float2 v = p - nearest;
                    float d2 = dot(v, v);
                    if (d2 < distance2) {
                        distance2 = d2;
                        delta = v;
                        // Its positive length cannot change the inward/outward sign.
                        // Keep the winning edge unnormalized: the distance gradient
                        // supplies the normal except exactly on the outline. This
                        // avoids normalizing every improving candidate per fragment.
                        outward = float2(edge.y, -edge.x);
                    }
                }
            }
            }
            if (segmentCount > 40 && groupMayImprove(p, segmentGroupBounds[5], distance2)) {
            for (int i = 40; i < 48; i++) {
                // The count is uniform across the lens; inactive segments cannot affect the field.
                if (i >= segmentCount) { break; }
                {
                    float4 segment = segments[i];
                    float2 edge = segment.zw - segment.xy;
                    float2 nearest = segment.xy + edge * sat(dot(p - segment.xy, edge) / max(dot(edge, edge), 1e-12));
                    float2 v = p - nearest;
                    float d2 = dot(v, v);
                    if (d2 < distance2) {
                        distance2 = d2;
                        delta = v;
                        // Its positive length cannot change the inward/outward sign.
                        // Keep the winning edge unnormalized: the distance gradient
                        // supplies the normal except exactly on the outline. This
                        // avoids normalizing every improving candidate per fragment.
                        outward = float2(edge.y, -edge.x);
                    }
                }
            }
            }
            if (segmentCount > 48 && groupMayImprove(p, segmentGroupBounds[6], distance2)) {
            for (int i = 48; i < 56; i++) {
                // The count is uniform across the lens; inactive segments cannot affect the field.
                if (i >= segmentCount) { break; }
                {
                    float4 segment = segments[i];
                    float2 edge = segment.zw - segment.xy;
                    float2 nearest = segment.xy + edge * sat(dot(p - segment.xy, edge) / max(dot(edge, edge), 1e-12));
                    float2 v = p - nearest;
                    float d2 = dot(v, v);
                    if (d2 < distance2) {
                        distance2 = d2;
                        delta = v;
                        // Its positive length cannot change the inward/outward sign.
                        // Keep the winning edge unnormalized: the distance gradient
                        // supplies the normal except exactly on the outline. This
                        // avoids normalizing every improving candidate per fragment.
                        outward = float2(edge.y, -edge.x);
                    }
                }
            }
            }
            if (segmentCount > 56 && groupMayImprove(p, segmentGroupBounds[7], distance2)) {
            for (int i = 56; i < 64; i++) {
                // The count is uniform across the lens; inactive segments cannot affect the field.
                if (i >= segmentCount) { break; }
                {
                    float4 segment = segments[i];
                    float2 edge = segment.zw - segment.xy;
                    float2 nearest = segment.xy + edge * sat(dot(p - segment.xy, edge) / max(dot(edge, edge), 1e-12));
                    float2 v = p - nearest;
                    float d2 = dot(v, v);
                    if (d2 < distance2) {
                        distance2 = d2;
                        delta = v;
                        // Its positive length cannot change the inward/outward sign.
                        // Keep the winning edge unnormalized: the distance gradient
                        // supplies the normal except exactly on the outline. This
                        // avoids normalizing every improving candidate per fragment.
                        outward = float2(edge.y, -edge.x);
                    }
                }
            }
            }
            if (segmentCount > 64 && groupMayImprove(p, segmentGroupBounds[8], distance2)) {
            for (int i = 64; i < 72; i++) {
                // The count is uniform across the lens; inactive segments cannot affect the field.
                if (i >= segmentCount) { break; }
                {
                    float4 segment = segments[i];
                    float2 edge = segment.zw - segment.xy;
                    float2 nearest = segment.xy + edge * sat(dot(p - segment.xy, edge) / max(dot(edge, edge), 1e-12));
                    float2 v = p - nearest;
                    float d2 = dot(v, v);
                    if (d2 < distance2) {
                        distance2 = d2;
                        delta = v;
                        // Its positive length cannot change the inward/outward sign.
                        // Keep the winning edge unnormalized: the distance gradient
                        // supplies the normal except exactly on the outline. This
                        // avoids normalizing every improving candidate per fragment.
                        outward = float2(edge.y, -edge.x);
                    }
                }
            }
            }
            if (segmentCount > 72 && groupMayImprove(p, segmentGroupBounds[9], distance2)) {
            for (int i = 72; i < 80; i++) {
                // The count is uniform across the lens; inactive segments cannot affect the field.
                if (i >= segmentCount) { break; }
                {
                    float4 segment = segments[i];
                    float2 edge = segment.zw - segment.xy;
                    float2 nearest = segment.xy + edge * sat(dot(p - segment.xy, edge) / max(dot(edge, edge), 1e-12));
                    float2 v = p - nearest;
                    float d2 = dot(v, v);
                    if (d2 < distance2) {
                        distance2 = d2;
                        delta = v;
                        // Its positive length cannot change the inward/outward sign.
                        // Keep the winning edge unnormalized: the distance gradient
                        // supplies the normal except exactly on the outline. This
                        // avoids normalizing every improving candidate per fragment.
                        outward = float2(edge.y, -edge.x);
                    }
                }
            }
            }
            if (segmentCount > 80 && groupMayImprove(p, segmentGroupBounds[10], distance2)) {
            for (int i = 80; i < 88; i++) {
                // The count is uniform across the lens; inactive segments cannot affect the field.
                if (i >= segmentCount) { break; }
                {
                    float4 segment = segments[i];
                    float2 edge = segment.zw - segment.xy;
                    float2 nearest = segment.xy + edge * sat(dot(p - segment.xy, edge) / max(dot(edge, edge), 1e-12));
                    float2 v = p - nearest;
                    float d2 = dot(v, v);
                    if (d2 < distance2) {
                        distance2 = d2;
                        delta = v;
                        // Its positive length cannot change the inward/outward sign.
                        // Keep the winning edge unnormalized: the distance gradient
                        // supplies the normal except exactly on the outline. This
                        // avoids normalizing every improving candidate per fragment.
                        outward = float2(edge.y, -edge.x);
                    }
                }
            }
            }
            if (segmentCount > 88 && groupMayImprove(p, segmentGroupBounds[11], distance2)) {
            for (int i = 88; i < 96; i++) {
                // The count is uniform across the lens; inactive segments cannot affect the field.
                if (i >= segmentCount) { break; }
                {
                    float4 segment = segments[i];
                    float2 edge = segment.zw - segment.xy;
                    float2 nearest = segment.xy + edge * sat(dot(p - segment.xy, edge) / max(dot(edge, edge), 1e-12));
                    float2 v = p - nearest;
                    float d2 = dot(v, v);
                    if (d2 < distance2) {
                        distance2 = d2;
                        delta = v;
                        // Its positive length cannot change the inward/outward sign.
                        // Keep the winning edge unnormalized: the distance gradient
                        // supplies the normal except exactly on the outline. This
                        // avoids normalizing every improving candidate per fragment.
                        outward = float2(edge.y, -edge.x);
                    }
                }
            }
            }
            if (segmentCount > 96 && groupMayImprove(p, segmentGroupBounds[12], distance2)) {
            for (int i = 96; i < 104; i++) {
                // The count is uniform across the lens; inactive segments cannot affect the field.
                if (i >= segmentCount) { break; }
                {
                    float4 segment = segments[i];
                    float2 edge = segment.zw - segment.xy;
                    float2 nearest = segment.xy + edge * sat(dot(p - segment.xy, edge) / max(dot(edge, edge), 1e-12));
                    float2 v = p - nearest;
                    float d2 = dot(v, v);
                    if (d2 < distance2) {
                        distance2 = d2;
                        delta = v;
                        // Its positive length cannot change the inward/outward sign.
                        // Keep the winning edge unnormalized: the distance gradient
                        // supplies the normal except exactly on the outline. This
                        // avoids normalizing every improving candidate per fragment.
                        outward = float2(edge.y, -edge.x);
                    }
                }
            }
            }
            if (segmentCount > 104 && groupMayImprove(p, segmentGroupBounds[13], distance2)) {
            for (int i = 104; i < 112; i++) {
                // The count is uniform across the lens; inactive segments cannot affect the field.
                if (i >= segmentCount) { break; }
                {
                    float4 segment = segments[i];
                    float2 edge = segment.zw - segment.xy;
                    float2 nearest = segment.xy + edge * sat(dot(p - segment.xy, edge) / max(dot(edge, edge), 1e-12));
                    float2 v = p - nearest;
                    float d2 = dot(v, v);
                    if (d2 < distance2) {
                        distance2 = d2;
                        delta = v;
                        // Its positive length cannot change the inward/outward sign.
                        // Keep the winning edge unnormalized: the distance gradient
                        // supplies the normal except exactly on the outline. This
                        // avoids normalizing every improving candidate per fragment.
                        outward = float2(edge.y, -edge.x);
                    }
                }
            }
            }
            if (segmentCount > 112 && groupMayImprove(p, segmentGroupBounds[14], distance2)) {
            for (int i = 112; i < 120; i++) {
                // The count is uniform across the lens; inactive segments cannot affect the field.
                if (i >= segmentCount) { break; }
                {
                    float4 segment = segments[i];
                    float2 edge = segment.zw - segment.xy;
                    float2 nearest = segment.xy + edge * sat(dot(p - segment.xy, edge) / max(dot(edge, edge), 1e-12));
                    float2 v = p - nearest;
                    float d2 = dot(v, v);
                    if (d2 < distance2) {
                        distance2 = d2;
                        delta = v;
                        // Its positive length cannot change the inward/outward sign.
                        // Keep the winning edge unnormalized: the distance gradient
                        // supplies the normal except exactly on the outline. This
                        // avoids normalizing every improving candidate per fragment.
                        outward = float2(edge.y, -edge.x);
                    }
                }
            }
            }
            if (segmentCount > 120 && groupMayImprove(p, segmentGroupBounds[15], distance2)) {
            for (int i = 120; i < 128; i++) {
                // The count is uniform across the lens; inactive segments cannot affect the field.
                if (i >= segmentCount) { break; }
                {
                    float4 segment = segments[i];
                    float2 edge = segment.zw - segment.xy;
                    float2 nearest = segment.xy + edge * sat(dot(p - segment.xy, edge) / max(dot(edge, edge), 1e-12));
                    float2 v = p - nearest;
                    float d2 = dot(v, v);
                    if (d2 < distance2) {
                        distance2 = d2;
                        delta = v;
                        // Its positive length cannot change the inward/outward sign.
                        // Keep the winning edge unnormalized: the distance gradient
                        // supplies the normal except exactly on the outline. This
                        // avoids normalizing every improving candidate per fragment.
                        outward = float2(edge.y, -edge.x);
                    }
                }
            }
            }
        } else {
            for (int i = 0; i < 128; i++) {
                // The count is uniform across the lens; inactive segments cannot affect the field.
                if (i >= segmentCount) { break; }
                {
                    float4 segment = segments[i];
                    float2 edge = segment.zw - segment.xy;
                    float2 nearest = segment.xy + edge * sat(dot(p - segment.xy, edge) / max(dot(edge, edge), 1e-12));
                    float2 v = p - nearest;
                    float d2 = dot(v, v);
                    if (d2 < distance2) {
                        distance2 = d2;
                        delta = v;
                        // Its positive length cannot change the inward/outward sign.
                        // Keep the winning edge unnormalized: the distance gradient
                        // supplies the normal except exactly on the outline. This
                        // avoids normalizing every improving candidate per fragment.
                        outward = float2(edge.y, -edge.x);
                    }
                }
            }
        }
        float direction = dot(delta, outward) >= 0.0 ? 1.0 : -1.0;
        float distance = sqrt(distance2);
        float2 normal = distance > 0.00001 ? delta * direction / distance : normalize(outward);
        normal = float2(normal.x, -normal.y) * sign(point);
        return float3(distance * direction, normal);
    }
    return float3(-edgeDepth, 0.0, 0.0);
}
// The backdrop owns its RGB. Materials change sampling and the optical rim only.
float3 transfer(float3 color) { return sat3(color); }
float3 softenNeutralBody(float3 color) {
    if (bodySoftening <= 0.0) return color;
    float luma = dot(color, float3(0.2126, 0.7152, 0.0722));
    float chroma = max(max(color.r, color.g), color.b) - min(min(color.r, color.g), color.b);
    float neutral = 1.0 - smoothstep(0.08, 0.24, chroma);
    float middle = smoothstep(0.14, 0.34, luma) * (1.0 - smoothstep(0.68, 0.88, luma));
    float scattering = bodySoftening * 0.18 * neutral * middle;
    return color + (float3(1.0) - color) * scattering;
}
float3 straight(half4 c) { return float3(c.rgb) / max(float(c.a), 0.00001); }

half4 main(float2 fragCoord) {
    float2 point = (fragCoord - origin) / density - size * 0.5;
    if (abs(point.x) > size.x * 0.5 + 1.5 || abs(point.y) > size.y * 0.5 + 1.5) { return half4(0.0); }
    float2 inner = size * 0.5 - abs(point);
    // A provably interior rectangle stays >=20dp from every outline segment.
    // The upstream optical rim is identically zero there, so a moving large
    // surface does not evaluate the 128-edge loop over its entire interior.
    bool deepInterior = (inner.x >= cornerReach + edgeDepth && inner.y >= edgeDepth)
        || (inner.y >= cornerReach + edgeDepth && inner.x >= edgeDepth);
    float3 field;
    if (useSegments > 0.5 && deepInterior) { field = float3(-edgeDepth, 0.0, 0.0); }
    else { field = shape(point); }
    float d = field.x;
    float2 n = field.yz;
    // AGSL has no derivatives. For a signed-distance field this approximates
    // the upstream max(fwidth(d), 1/dpr) using the analytic local gradient.
    float aa = max(abs(n.x) + abs(n.y), 1.0) / density;
    if (d > 0.5 + aa) { return half4(0.0); }
    float coverage = sat(0.5 - d / aa);
    float depth = sat(-d / edgeDepth);
    float edge = 1.0 - sat(sqrt((2.0 - depth) * depth));

    // WGSL R,G=0.5-normal*edge*0.5; SVG scale=2*refraction.
    float2 sampleAt = fragCoord - n * edge * refraction * density;
    half4 sampled = background.eval(clamp(sampleAt, float2(0.5), bufferSize - float2(0.5)));
    float3 color = straight(sampled);
    color = transfer(color);
    color = softenNeutralBody(color);
    float tintWeight = tintEnabled * step(0.10, (max(max(tint.r,tint.g),tint.b) - min(min(tint.r,tint.g),tint.b)) / max(max(max(tint.r,tint.g),tint.b),0.00001));
    if (tintWeight > 0.0) {
        float luminance = dot(color, float3(0.213, 0.715, 0.072));
        float body = regular > 0.5 ? 0.78 : 0.68;
        color = mix(color, tint * (body + (1.0 - body) * luminance), tintWeight);
    }

    // The existing deep-interior field has n=(0,0): every directional rim term
    // below is zero. Keep the original coverage and source-alpha transfer.
    if (useSegments > 0.5 && deepInterior) {
        float alpha = coverage * opacity * sat(float(sampled.a));
        return half4(half3(color * alpha), half(alpha));
    }

    float directional = pow(sat((abs(n.y) - 0.47132836) / 0.52867164), 1.25);
    float diffuseDir = pow(sat((abs(n.y) - 0.76354940) / 0.23645060), 1.25);
    float stroke = sat((d + highlightWidth) / aa + 0.5) * sat(0.5 - d / aa);
    float specular = directional * stroke;
    specular = specular / (1.0 + 0.5 * (1.0 - specular));
    float softFalloff = 1.0 - sat(-d / softGlow);
    float diffuse = diffuseDir * 0.18 * softFalloff * softFalloff * coverage;
    float highlight = sat((specular * mix(1.0, 0.82, dark) + diffuse * mix(1.0, 0.40, dark)) * highlightIntensity);

    float adjusted = d - 0.5;
    float falloff = 1.0 - sat(-adjusted / 0.5);
    float ramp = mix(falloff > 0.0 ? 1.0 : 0.0, falloff, 0.75);
    float outline = ramp * sat((adjusted + 0.5) / aa + 0.5) * sat(-adjusted / aa + 0.5);
    float2 weights = clamp((float2(n.x, -n.x) - 0.55702283) / 0.44297717, float2(0.0), float2(1.0)) * outline;
    float shade = dot(weights / (1.0 + 0.4 * (1.0 - weights)), float2(1.0));
    float outlineAlpha = shade * mix(0.48, 0.60, dark) * opacity * darkOutline * sat(float(sampled.a));
    float highlightAlpha = highlight * opacity * sat(float(sampled.a));
    float3 lightColor = mix(float3(mix(1.0, 0.82, dark)), 0.45 + 0.55 * tint, tintWeight);

    // Same merge order as SVG: masked material -> black outline -> highlight.
    // A clipped source can contain transparent pixels while a sheet opens.
    // Preserve its coverage: tone mapping transparent RGB must not create an
    // opaque dark material. Opaque page sampling retains the original optics.
    float alpha = coverage * opacity * sat(float(sampled.a));
    float3 premultiplied = color * alpha;
    premultiplied *= 1.0 - outlineAlpha;
    alpha = outlineAlpha + alpha * (1.0 - outlineAlpha);
    premultiplied = lightColor * highlightAlpha + premultiplied * (1.0 - highlightAlpha);
    alpha = highlightAlpha + alpha * (1.0 - highlightAlpha);
    return half4(half3(premultiplied), half(alpha));
}
    """

    private const val LegacyHighlight = "float highlight = sat((specular * mix(1.0, 0.82, dark) + diffuse * mix(1.0, 0.40, dark)) * highlightIntensity);"
    private const val LegacyOutline = "float outlineAlpha = shade * mix(0.48, 0.60, dark) * opacity * darkOutline * sat(float(sampled.a));"

    // Bake the fixed gains into existing coefficients: no extra per-fragment uniform or multiply.
    // Role gains and the existing narrow optical geometry stay independent of body transmission.
    private val ControlSource: String by lazy {
        specialized(
            "float highlight = sat((specular * mix(0.96, 0.7872, dark) + diffuse * mix(0.82, 0.328, dark)) * highlightIntensity);",
            "float outlineAlpha = shade * mix(0.432, 0.54, dark) * opacity * darkOutline * sat(float(sampled.a));",
        )
    }
    private val ContentSource: String by lazy {
        specialized(
            "float highlight = sat((specular * mix(0.62, 0.5084, dark) + diffuse * mix(0.42, 0.168, dark)) * highlightIntensity);",
            "float outlineAlpha = shade * mix(0.2976, 0.372, dark) * opacity * darkOutline * sat(float(sampled.a));",
        )
    }

    /** The action buttons share code and the layout of six scalar coefficients. */
    internal val batchActionRoleSource: String by lazy {
        val coefficients = "uniform float4 batchHighlightGains;\nuniform float2 batchOutlineGains;"
        specialized(
            "float highlight = sat((specular * mix(batchHighlightGains.x, batchHighlightGains.y, dark) + diffuse * mix(batchHighlightGains.z, batchHighlightGains.w, dark)) * highlightIntensity);",
            "float outlineAlpha = shade * mix(batchOutlineGains.x, batchOutlineGains.y, dark) * opacity * darkOutline * sat(float(sampled.a));",
        ).replace("uniform float darkOutline;", "uniform float darkOutline;\n$coefficients")
    }

    private const val LegacyEdge = "float edge = 1.0 - sat(sqrt((2.0 - depth) * depth));"
    private const val LegacyTransfer = "color = transfer(color);"
    private val OpticalRimSource: String by lazy { opticalRimSource() }
    private val OpticalBodySource: String by lazy { opticalBodySource() }
    private val UnifiedSource: String by lazy { unifiedMiniPlayerSource() }
    private val SettingsTransmittingSource: String by lazy { settingsTransmittingSource(UnifiedSource) }

    fun sourceFor(role: GlassRenderRole, readabilityInk: GlassReadabilityInk = GlassReadabilityInk.NONE,
        opticalProfile: DemoGlassOpticalProfile = DemoGlassOpticalProfile.DEFAULT,
        opticalPass: MiniPlayerOpticalPass = MiniPlayerOpticalPass.COMPOSITE): String {
        if (opticalProfile == DemoGlassOpticalProfile.MINIPLAYER_UNIFIED) return UnifiedSource
        if (opticalProfile == DemoGlassOpticalProfile.SETTINGS_TRANSMITTING) return SettingsTransmittingSource
        if (opticalProfile == DemoGlassOpticalProfile.MINIPLAYER_OPTICAL) {
            return if (opticalPass == MiniPlayerOpticalPass.SOFT_BODY) OpticalBodySource else OpticalRimSource
        }
        return when (role) {
            GlassRenderRole.LEGACY, GlassRenderRole.LIFTED -> Source
            GlassRenderRole.CONTROL -> ControlSource
            GlassRenderRole.CONTENT -> ContentSource
        }
    }

    private fun unifiedMiniPlayerSource(): String {
        var source = miniPlayerSource(Source)
        // One transmitted image at every depth, before the interior early return.
        val tintStart = source.indexOf("    float tintWeight =")
        val tintEnd = source.indexOf("\n    }", tintStart) + "\n    }".length
        check(tintStart >= 0 && tintEnd > tintStart)
        return source.removeRange(tintStart, tintEnd)
            .replace("float directional = pow(sat((abs(n.y) - 0.47132836) / 0.52867164), 1.25);",
                """float rf = sat(dot(n, float2(-0.5527708, -0.8333458)));
    float rr = sat(dot(n, float2(0.5527708, 0.8333458)));
    float rimFront = rf * sqrt(rf);
    float rimReturn = rr * sqrt(rr);
    float directional = 0.18 + 0.82 * sat(rimFront + 0.46 * rimReturn);""")
            .replace("float diffuseDir = pow(sat((abs(n.y) - 0.76354940) / 0.23645060), 1.25);",
                "float diffuseDir = 0.10 + 0.90 * sat(rimFront + 0.30 * rimReturn);")
            .replace("float shade = dot(weights / (1.0 + 0.4 * (1.0 - weights)), float2(1.0));",
                """float wallDepth = max(-d, 0.0);
    float innerWall = smoothstep(0.10, 0.55, wallDepth) * (1.0 - smoothstep(0.85, 1.45, wallDepth));
    float shade = innerWall * (0.22 + 0.78 * pow(sat(dot(n, float2(0.5527708, 0.8333458))), 1.4));""")
            .replace(LegacyOutline,
                "float outlineAlpha = shade * mix(0.48, 0.60, dark) * opacity * darkOutline * sat(float(sampled.a));")
            .replace("float highlightAlpha = highlight * opacity;",
                "float highlightAlpha = highlight * opacity * sat(float(sampled.a));")
            .replace("float3 lightColor = mix(float3(mix(1.0, 0.82, dark)), 0.45 + 0.55 * tint, tintWeight);",
                "float3 lightColor = float3(1.0);")
    }

    // Settings keeps its explicit cache identity while sharing colour-faithful transmission.
    private fun settingsTransmittingSource(source: String): String = source

    /** The optical blend reaches deeper than refraction; its interior proof must do so too. */
    private fun opticalGeometrySource(): String {
        val reach = "max(edgeDepth, ${MiniPlayerOpticalMaterial.BlendEndDp})"
        return Source.replace("cornerReach + edgeDepth", "cornerReach + $reach")
            .replace("inner.y >= edgeDepth", "inner.y >= $reach")
            .replace("inner.x >= edgeDepth", "inner.x >= $reach")
            .replace("float3(-edgeDepth, 0.0, 0.0)", "float3(-$reach, 0.0, 0.0)")
    }

    private fun opticalBodySource(): String {
        val prefix = opticalGeometrySource().substringBefore("    float depth = sat(-d / edgeDepth);")
        // There is no refraction or edge-light work on the soft centre. Geometry and
        // coverage still use the same outline and source coordinates as the clear rim.
        return prefix + """
    float opticalMix = smoothstep(${MiniPlayerOpticalMaterial.BlendStartDp}, ${MiniPlayerOpticalMaterial.BlendEndDp}, max(-d, 0.0));
    half4 sampled = background.eval(clamp(fragCoord, float2(0.5), bufferSize - float2(0.5)));
    float3 color = sat3(straight(sampled));
    float alpha = coverage * opacity * sat(float(sampled.a)) * opticalMix;
    return half4(half3(color * alpha), half(alpha));
}
"""
    }

    private fun opticalRimSource(): String {
        var source = miniPlayerSource(opticalGeometrySource())
        val tintStart = source.indexOf("    float tintWeight =")
        val tintEnd = source.indexOf("\n    }", tintStart) + "\n    }".length
        check(tintStart >= 0 && tintEnd > tintStart)
        source = source.removeRange(tintStart, tintEnd)
        source = source.replace(
            "float directional = pow(sat((abs(n.y) - 0.47132836) / 0.52867164), 1.25);",
            "float rd = sat(dot(n, float2(-0.5527708, -0.8333458))); float directional = rd * sqrt(rd);")
            .replace("float diffuseDir = pow(sat((abs(n.y) - 0.76354940) / 0.23645060), 1.25);",
                "float diffuseDir = sat(dot(n, float2(-0.5527708, -0.8333458)));")
            .replace("float shade = dot(weights / (1.0 + 0.4 * (1.0 - weights)), float2(1.0));",
                "float shade = pow(sat(dot(n, float2(0.5527708, 0.8333458))), 1.4) * outline;")
            .replace("float outlineAlpha = shade * mix(0.48, 0.60, dark) * opacity * darkOutline;",
                "float outlineAlpha = shade * mix(0.48, 0.60, dark) * opacity * darkOutline * sat(float(sampled.a));")
            .replace("float highlightAlpha = highlight * opacity;",
                "float highlightAlpha = highlight * opacity * sat(float(sampled.a));")
            .replace("float3 lightColor = mix(float3(mix(1.0, 0.82, dark)), 0.45 + 0.55 * tint, tintWeight);",
                "float3 lightColor = float3(1.0);")
        val weight = "(1.0 - smoothstep(${MiniPlayerOpticalMaterial.BlendStartDp}, ${MiniPlayerOpticalMaterial.BlendEndDp}, max(-d, 0.0)))"
        return source.replace("return half4(half3(color * alpha), half(alpha));",
            "return half4(half3(color * alpha), half(alpha)) * half($weight);")
            .replace("return half4(half3(premultiplied), half(alpha));",
                "return half4(half3(premultiplied), half(alpha)) * half($weight);")
    }

    private fun miniPlayerSource(source: String): String {
        check(source.indexOf(LegacyEdge) == source.lastIndexOf(LegacyEdge) && source.contains(LegacyEdge))
        check(source.indexOf(LegacyTransfer) == source.lastIndexOf(LegacyTransfer) && source.contains(LegacyTransfer))
        // Bounded reverse smoothstep: full deflection at the edge and zero in the
        // interior, with zero slope at both ends. edgeDepth sets its wider shoulder.
        // Keep actual centre RGB/black level instead of the shared REGULAR grey floor.
        // No additional background sample, uniform, clock or change to source alpha.
        return source.replace(LegacyEdge, "float edge = (1.0 - depth) * (1.0 - depth) * (1.0 + 2.0 * depth);")
            .replace(LegacyTransfer, "color = sat3(color);")
    }

    private fun specialized(highlight: String, outline: String): String {
        check(Source.indexOf(LegacyHighlight) == Source.lastIndexOf(LegacyHighlight) && Source.contains(LegacyHighlight))
        check(Source.indexOf(LegacyOutline) == Source.lastIndexOf(LegacyOutline) && Source.contains(LegacyOutline))
        return Source.replace(LegacyHighlight, highlight).replace(LegacyOutline, outline)
    }
}

/** Owned by one lens. Canonical role/ink/profile keys bound this cache, including failed programs. */
internal class DemoGlassRolePrograms<T : Any>(private val compile: (String) -> T) {
    private data class Key(val role: GlassRenderRole, val ink: GlassReadabilityInk,
        val opticalProfile: DemoGlassOpticalProfile, val opticalPass: MiniPlayerOpticalPass)
    private val programs = mutableMapOf<Key, T?>()

    fun get(role: GlassRenderRole, readabilityInk: GlassReadabilityInk = GlassReadabilityInk.NONE,
        opticalProfile: DemoGlassOpticalProfile = DemoGlassOpticalProfile.DEFAULT,
        opticalPass: MiniPlayerOpticalPass = MiniPlayerOpticalPass.COMPOSITE): T? {
        val optical = opticalProfile == DemoGlassOpticalProfile.MINIPLAYER_OPTICAL
        val reference = optical || opticalProfile.usesUnifiedSurface
        val canonical = if (reference || role == GlassRenderRole.LIFTED) GlassRenderRole.LEGACY else role
        val ink = if (reference) GlassReadabilityInk.NONE else readabilityInk
        val pass = if (optical) {
            if (opticalPass == MiniPlayerOpticalPass.SOFT_BODY) opticalPass else MiniPlayerOpticalPass.RAW_RIM
        } else MiniPlayerOpticalPass.COMPOSITE
        val key = Key(canonical, ink, opticalProfile, pass)
        if (programs.containsKey(key)) return programs[key]
        return runCatching { compile(DemoGlassShader.sourceFor(canonical, ink, opticalProfile, pass)) }.getOrNull().also {
            programs[key] = it
        }
    }
}
