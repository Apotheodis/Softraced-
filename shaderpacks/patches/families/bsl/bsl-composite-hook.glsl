// Softraced Compatibility Engine — BSL Family G-Buffer Lighting Composite Hook
// Compatible with GLSL 120 (BSL v8-v10 world0/world-1/world1 composite.fsh).
// Reads Softraced direct (sr_dir) and indirect GI (sr_gi) ping-pong images when active.
// Falls back cleanly to untouched BSL lighting when Softraced is disabled or alpha <= 0.

#if defined(FSH) || !defined(VSH)
uniform sampler2D sr_dir;
uniform sampler2D sr_gi;

vec3 srCompatApplyLighting(vec3 baseColor, vec2 uv, int frameIdx, float depth0) {
    // Preserve sky pixels untouched.
    if (depth0 >= 1.0) {
        return baseColor;
    }
    // Softraced sr_dir and sr_gi use 2.0x width ping-pong halves indexed by frameCounter parity.
    float srHalf = mod(float(frameIdx), 2.0) * 0.5;
    vec2 srUv = vec2(clamp(uv.x, 0.0, 1.0) * 0.5 + srHalf, clamp(uv.y, 0.0, 1.0));
    vec4 srDirect = texture2D(sr_dir, srUv);
    vec4 srIndirect = texture2D(sr_gi, srUv);

    // Alpha <= 0 (including zero-cleared textures when compute passes are inactive) disables blending.
    float directMask = step(0.0001, srDirect.a);
    float giMask = step(0.0001, srIndirect.a);
    float activeMask = clamp(max(directMask, giMask), 0.0, 1.0);

    vec3 srRadiance = max(srDirect.rgb, vec3(0.0)) * (0.5 * directMask)
                    + max(srIndirect.rgb, vec3(0.0)) * (0.35 * giMask);
    return mix(baseColor, baseColor + srRadiance, activeMask);
}
#endif
