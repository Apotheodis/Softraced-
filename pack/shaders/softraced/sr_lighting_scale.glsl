// Shared lighting-buffer coordinate mapping for adjustable lower-resolution Softraced lighting.
// When SR_LOW_RES_LIGHTING is enabled with SR_LIGHTING_SCALE < 100 (default 75%), all Softraced
// compute dispatches run at the reduced workGroupsRender scale over [0, srBufferSize()) while
// full-resolution G-buffer reads map each lighting texel to its exact representative full-res pixel.
#ifndef SR_LIGHTING_SCALE_INCLUDED
#define SR_LIGHTING_SCALE_INCLUDED

ivec2 srBufferSize() {
    ivec2 fullSize = max(ivec2(1), ivec2(screenSize));
    #if SR_EFFECTIVE_LIGHTING_SCALE == 50
        return max(ivec2(1), ivec2(floor(vec2(fullSize) * 0.5)));
    #elif SR_EFFECTIVE_LIGHTING_SCALE == 75
        return max(ivec2(1), ivec2(floor(vec2(fullSize) * 0.75)));
    #else
        return fullSize;
    #endif
}

ivec2 srLightToFullPx(ivec2 lpx, ivec2 lightSize) {
    ivec2 fullSize = max(ivec2(1), ivec2(screenSize));
    if (lightSize == fullSize) return clamp(lpx, ivec2(0), fullSize - 1);
    vec2 uv = (vec2(lpx) + 0.5) / vec2(lightSize);
    return clamp(ivec2(floor(uv * vec2(fullSize))), ivec2(0), fullSize - 1);
}

#endif
