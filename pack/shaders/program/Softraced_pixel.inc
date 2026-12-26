// Shared pixel reconstruction and receiver validity helpers for Softraced compute passes.
// Needs these declared before inclusion:
// uniforms depthtex1, colortex3, gbufferProjectionInverse, gbufferModelViewInverse, cameraPosition, screenSize, taaOffset
// and srBufferSize() returning the current lighting buffer dimensions.
#include "/softraced/sr_lighting_scale.glsl"
bool srDepthIsValid(float d) {
	return !isnan(d) && !isinf(d) && d > 0.0;
}
bool srNormalIsValid(vec3 n) {
	return !any(isnan(n)) && !any(isinf(n)) && dot(n, n) > 0.5;
}
// Smooth motion-weighted history confidence:
//   - <= 0.35 px (stationary / sub-pixel TAA jitter): full 1.0 stability
//   - fast camera pans: smooth exponential + smoothstep decay to shed ghosting cleanly
float srMotionHistoryConfidence(float motionPixels) {
	if (isnan(motionPixels) || isinf(motionPixels)) return 0.0;
	float effectiveMotion = max(motionPixels - 0.35, 0.0);
	return clamp(exp(-0.035 * effectiveMotion) * (1.0 - 0.45 * smoothstep(4.0, 24.0, effectiveMotion)), 0.0, 1.0);
}
vec3 SrDecodeNormal(vec2 e) {
	if (any(isnan(e)) || any(isinf(e))) return vec3(0.0);
	vec2 p = clamp(e, 0.0, 1.0) * 2.0 - 1.0;
	vec3 n = vec3(p, 1.0 - abs(p.x) - abs(p.y));
	if (n.z <= 0.0) n.xy = (1.0 - abs(n.yx)) * mix(vec2(-1.0), vec2(1.0), greaterThanEqual(n.xy, vec2(0.0)));
	float len2 = dot(n, n);
	return len2 > 1e-12 ? n * inversesqrt(len2) : vec3(0.0);
}
vec2 SrEncodeHistoryNormal(vec3 n) {
	if (!srNormalIsValid(n)) return vec2(-1.0);
	n /= max(abs(n.x) + abs(n.y) + abs(n.z), 1e-6);
	vec2 p = n.xy;
	if (n.z < 0.0) p = (1.0 - abs(p.yx)) * mix(vec2(-1.0), vec2(1.0), greaterThanEqual(p, vec2(0.0)));
	return clamp(p * 0.5 + 0.5, 0.0, 1.0);
}
vec3 SrDecodeHistoryNormal(vec2 encoded) {
	if (any(isnan(encoded)) || any(isinf(encoded)) || encoded.x < 0.0 || encoded.y < 0.0) return vec3(0.0);
	vec2 p = clamp(encoded, 0.0, 1.0) * 2.0 - 1.0;
	vec3 n = vec3(p, 1.0 - abs(p.x) - abs(p.y));
	if (n.z <= 0.0) n.xy = (1.0 - abs(n.yx)) * mix(vec2(-1.0), vec2(1.0), greaterThanEqual(n.xy, vec2(0.0)));
	float len2 = dot(n, n);
	return len2 > 1e-12 ? n * inversesqrt(len2) : vec3(0.0);
}
// Lightweight view-distance reconstruction without colortex3 or model-view transforms.
// Used when neighbor surface normals are reused directly from packed reservoir metadata.
bool SrReconstructDepth(ivec2 px, out float dist) {
	ivec2 gpx = srLightToFullPx(px, srBufferSize());
	float depth = texelFetch(depthtex1, gpx, 0).x;
	depth += 0.38 * step(depth, 0.56);
	dist = 0.0;
	if (isnan(depth) || isinf(depth) || depth <= 0.0 || depth >= 0.99999) return false;
	vec2 uv = (vec2(gpx) + 0.5) / screenSize;
	vec3 ndc = vec3(uv, depth) * 2.0 - 1.0;
	#ifdef TAA_ENABLED
		ndc.xy -= taaOffset;
	#endif
	vec4 v4 = gbufferProjectionInverse * vec4(ndc, 1.0);
	if (isnan(v4.w) || isinf(v4.w) || abs(v4.w) <= 1e-7) return false;
	vec3 viewPos = v4.xyz / v4.w;
	dist = length(viewPos);
	return srDepthIsValid(dist);
}
// false = sky or invalid receiver geometry. Otherwise fills grid-local position, world-space normal and view distance.
bool SrReconstruct(ivec2 px, out vec3 local, out vec3 N, out float dist) {
	ivec2 gpx = srLightToFullPx(px, srBufferSize());
	float depth = texelFetch(depthtex1, gpx, 0).x;
	depth += 0.38 * step(depth, 0.56);
	local = vec3(0.0); N = vec3(0.0, 1.0, 0.0); dist = 0.0;
	if (isnan(depth) || isinf(depth) || depth <= 0.0 || depth >= 0.99999) return false;
	vec2 uv = (vec2(gpx) + 0.5) / screenSize;
	vec3 ndc = vec3(uv, depth) * 2.0 - 1.0;
	#ifdef TAA_ENABLED
		ndc.xy -= taaOffset;
	#endif
	vec4 v4 = gbufferProjectionInverse * vec4(ndc, 1.0);
	if (isnan(v4.w) || isinf(v4.w) || abs(v4.w) <= 1e-7) return false;
	vec3 viewPos = v4.xyz / v4.w;
	dist = length(viewPos);
	if (!srDepthIsValid(dist)) return false;
	vec3 viewNormal = SrDecodeNormal(texelFetch(colortex3, gpx, 0).xy);
	if (!srNormalIsValid(viewNormal)) return false;
	vec3 worldNormal = mat3(gbufferModelViewInverse) * viewNormal;
	float normalLen2 = dot(worldNormal, worldNormal);
	if (isnan(normalLen2) || isinf(normalLen2) || normalLen2 <= 1e-12) return false;
	N = worldNormal * inversesqrt(normalLen2);
	vec3 scenePos = mat3(gbufferModelViewInverse) * viewPos + gbufferModelViewInverse[3].xyz;
	local = scenePos + cameraPosition - vec3(srOrigin.xyz);
	return !any(isnan(local)) && !any(isinf(local));
}
