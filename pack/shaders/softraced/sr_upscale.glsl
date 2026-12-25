// Edge-aware depth + normal bilateral upscaler for Softraced lower-resolution lighting buffers.
// When SR_LIGHTING_SCALE == 100 (or lighting buffer size == screenSize), falls through to an exact
// single texelFetch with zero overhead.
#ifndef SR_UPSCALE_INCLUDED
#define SR_UPSCALE_INCLUDED

#include "/softraced/sr_lighting_scale.glsl"

ivec2 srUpscaleLightSize(sampler2D img) {
    return min(srBufferSize(), max(ivec2(1), textureSize(img, 0) / ivec2(2, 1)));
}

ivec2 srUpscaleFullPx(ivec2 lpx, ivec2 lightSize, ivec2 fullSize) {
    vec2 uv = (vec2(lpx) + 0.5) / vec2(lightSize);
    return clamp(ivec2(floor(uv * vec2(fullSize))), ivec2(0), fullSize - 1);
}

vec3 srUpscaleDecodeNormal(vec2 e) {
    vec2 p = e * 2.0 - 1.0;
    vec3 n = vec3(p, 1.0 - abs(p.x) - abs(p.y));
    if (n.z <= 0.0) n.xy = (1.0 - abs(n.yx)) * mix(vec2(-1.0), vec2(1.0), greaterThanEqual(n.xy, vec2(0.0)));
    return normalize(n);
}

float srUpscaleLinearDist(ivec2 gpx) {
    float depth = texelFetch(depthtex1, gpx, 0).x;
    depth += 0.38 * step(depth, 0.56);
    if (depth >= 0.99999) return 0.0;
    vec2 uv = (vec2(gpx) + 0.5) / screenSize;
    vec3 ndc = vec3(uv, depth) * 2.0 - 1.0;
    #ifdef TAA_ENABLED
        ndc.xy -= taaOffset;
    #endif
    vec4 v4 = gbufferProjectionInverse * vec4(ndc, 1.0);
    return length(v4.xyz / v4.w);
}

vec4 srFetchBilateral(sampler2D img, ivec2 t) {
    ivec2 fullSize = max(ivec2(1), ivec2(screenSize));
    ivec2 lightSize = srUpscaleLightSize(img);
    int xOff = (frameCounter & 1) == 0 ? 0 : lightSize.x;

    // Fast path: 100% native full resolution -> exact 1:1 texelFetch, zero extra cost.
    if (lightSize == fullSize) {
        return texelFetch(img, clamp(t, ivec2(0), lightSize - 1) + ivec2(xOff, 0), 0);
    }

    vec2 uv = (vec2(t) + 0.5) / vec2(fullSize);
    vec2 lPos = uv * vec2(lightSize) - 0.5;
    ivec2 base = ivec2(floor(lPos));
    vec2 frac = clamp(lPos - vec2(base), vec2(0.0), vec2(1.0));

    // Preserve mod-inactive sentinel (alpha < 0) before any bilateral work.
    ivec2 nearest = clamp(ivec2(floor(uv * vec2(lightSize))), ivec2(0), lightSize - 1);
    vec4 nearestVal = texelFetch(img, nearest + ivec2(xOff, 0), 0);
    if (nearestVal.a < 0.0) return nearestVal;

    float centerDist = srUpscaleLinearDist(t);
    // Sky / background: no lighting reconstruction.
    if (centerDist <= 0.0) return vec4(0.0);
    float skyDepth = texelFetch(depthtex1, t, 0).x;
    skyDepth += 0.38 * step(skyDepth, 0.56);
    if (skyDepth >= 0.9999) return vec4(0.0);
    vec3 centerN = srUpscaleDecodeNormal(texelFetch(colortex3, t, 0).xy);

    // 2x2 depth + normal aware bilateral upsampling
    vec3 sum = vec3(0.0);
    float wSum = 0.0;
    float bestWeight = -1.0;
    vec4 bestVal = nearestVal;
    float depthSigma = max(0.08, 0.035 * centerDist);

    for (int dy = 0; dy <= 1; dy++) {
        for (int dx = 0; dx <= 1; dx++) {
            ivec2 lpx = clamp(base + ivec2(dx, dy), ivec2(0), lightSize - 1);
            vec4 sampleVal = texelFetch(img, lpx + ivec2(xOff, 0), 0);
            if (sampleVal.a <= 0.0) continue;

            ivec2 repPx = srUpscaleFullPx(lpx, lightSize, fullSize);
            vec3 sampleN = srUpscaleDecodeNormal(texelFetch(colortex3, repPx, 0).xy);

            float wx = dx == 0 ? (1.0 - frac.x) : frac.x;
            float wy = dy == 0 ? (1.0 - frac.y) : frac.y;
            float spatialW = max(wx * wy, 1e-4);

            float ndot = max(dot(centerN, sampleN), 0.0);
            float normalW = pow(ndot, 24.0);
            float depthDiff = abs(sampleVal.a - centerDist);
            float depthW = exp(-depthDiff / depthSigma);

            float w = spatialW * normalW * depthW;
            if (isnan(w) || isinf(w)) w = 0.0;
            if (w > bestWeight) {
                bestWeight = w;
                bestVal = sampleVal;
            }
            if (ndot >= 0.75 && depthDiff <= max(0.35, 0.12 * centerDist)) {
                sum += sampleVal.rgb * w;
                wSum += w;
            }
        }
    }

    if (wSum > 1e-5) {
        return vec4(sum / wSum, centerDist);
    }

    // Silhouette fallback: 3x3 neighborhood search prevents dark pinholes on thin geometry.
    vec3 fbSum = vec3(0.0);
    float fbW = 0.0;
    for (int dy = -1; dy <= 1; dy++) {
        for (int dx = -1; dx <= 1; dx++) {
            ivec2 lpx = clamp(nearest + ivec2(dx, dy), ivec2(0), lightSize - 1);
            vec4 sampleVal = texelFetch(img, lpx + ivec2(xOff, 0), 0);
            if (sampleVal.a <= 0.0) continue;
            ivec2 repPx = srUpscaleFullPx(lpx, lightSize, fullSize);
            vec3 sampleN = srUpscaleDecodeNormal(texelFetch(colortex3, repPx, 0).xy);
            float ndot = max(dot(centerN, sampleN), 0.0);
            float depthDiff = abs(sampleVal.a - centerDist);
            float w = pow(ndot, 8.0) * exp(-depthDiff / (depthSigma * 2.0));
            if (w > 1e-5) {
                fbSum += sampleVal.rgb * w;
                fbW += w;
            }
        }
    }
    if (fbW > 1e-5) {
        return vec4(fbSum / fbW, centerDist);
    }
    return bestVal.a >= 0.0 ? vec4(bestVal.rgb, centerDist) : vec4(0.0, 0.0, 0.0, centerDist);
}

vec4 SrFetchDirect(ivec2 t) { return srFetchBilateral(sr_dir, t); }
vec4 SrFetchGI(ivec2 t)     { return srFetchBilateral(sr_gi, t); }

#endif
