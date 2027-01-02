// Softraced ReSTIR GI (own implementation of the published idea, Ouyang et al. 2021 / Bitterli et al. 2020):
// Each pixel keeps one indirect-light sample (world-space hit point + outgoing radiance) in a reservoir; samples are reused from last
// frame (temporal) and neighbouring pixels (spatial). Reuse applies an unclamped area-to-solid-angle Jacobian; selected-path visibility
// and transparent throughput are evaluated once from the destination receiver after selection. Six-bit oct normals, M and age share gres1.w.
//   gres0 (rgba32f): xyz = hit point (world-space), w = W
//   gres1 (rgba32f): xyz = outgoing radiance at the hit, w = packed M, normal, and temporal age
#ifndef SR_RESTIR_GI_INCLUDED
#define SR_RESTIR_GI_INCLUDED
#include "/softraced/sr_lighting.glsl"

#ifndef SR_RESTIR_GI_MCAP
	#define SR_RESTIR_GI_MCAP 20.0
#endif
#ifndef SR_RESTIR_GI_MAX_AGE
	#define SR_RESTIR_GI_MAX_AGE 32.0
#endif
#ifndef SR_RESTIR_GI_CAMERA_CUT_DISTANCE
	#define SR_RESTIR_GI_CAMERA_CUT_DISTANCE 16.0
#endif
#ifndef SR_RESTIR_GI_CAMERA_CUT_COS
	#define SR_RESTIR_GI_CAMERA_CUT_COS 0.5
#endif

// Sky samples encode oct-normal (0, 0) as q = (32, 32). Reserve the otherwise
// unused sky+max-encoded-normal combination as a non-reusable marker for
// receiver-dependent endpoints such as refracted/reflected water paths.
const uint SR_GI_NON_REUSABLE_Q = 63u;
struct SrGiRes { vec3 hit; vec3 Lo; float W; float M; vec3 hitNormal; float age; bool nonReusable; };

vec2 srGiEncodeNormal(vec3 n) { return SrEncodeHistoryNormal(n); }
vec3 srGiDecodeNormal(vec2 encoded) { return SrDecodeHistoryNormal(encoded); }

bool srGiHistorySurfaceMatches(float historyDepth, float expectedDepth, vec3 historyNormal, vec3 currentNormal) {
	return historyDepth > 0.0
		&& abs(historyDepth - expectedDepth) <= max(0.1, 0.02 * expectedDepth)
		&& dot(historyNormal, currentNormal) >= 0.85;
}

uint srGiPackMetaWithFlags(float M, vec3 hitNormal, float age, bool nonReusable) {
	uint m = uint(clamp(round(M), 0.0, 31.0));
	uint sky = nonReusable || dot(hitNormal, hitNormal) < 0.5 ? 1u : 0u;
	vec2 oct = vec2(0.0);
	if (sky == 0u) {
		vec3 n = normalize(hitNormal);
		n /= abs(n.x) + abs(n.y) + abs(n.z);
		oct = n.xy;
		if (n.z < 0.0) oct = (1.0 - abs(oct.yx)) * mix(vec2(-1.0), vec2(1.0), greaterThanEqual(oct, vec2(0.0)));
	}
	uvec2 q = nonReusable ? uvec2(SR_GI_NON_REUSABLE_Q) : uvec2(round(clamp(oct * 0.5 + 0.5, 0.0, 1.0) * 63.0));
	uint ageBits = uint(clamp(round(age), 0.0, 63.0));
	// Six-bit octahedral normals free six payload bits for age. Store a finite
	// float bit pattern with a fixed exponent so all 24 payload bits survive exactly.
	return 0x40000000u | (sky << 23u) | (m << 18u) | (q.x << 12u) | (q.y << 6u) | ageBits;
}

uint srGiPackMeta(float M, vec3 hitNormal, float age) {
	return srGiPackMetaWithFlags(M, hitNormal, age, false);
}

SrGiRes srGiResLoad(vec4 a, vec4 b) {
	uint packedBits = floatBitsToUint(b.w);
	uint exponent = (packedBits >> 23u) & 255u;
	bool validMetadata = exponent == 128u || exponent == 129u;
	uint meta = packedBits & 0x00FFFFFFu;
	uint qx = (meta >> 12u) & 63u, qy = (meta >> 6u) & 63u;
	uint sky = (meta >> 23u) & 1u;
	bool nonReusable = sky != 0u && qx == SR_GI_NON_REUSABLE_Q && qy == SR_GI_NON_REUSABLE_Q;
	vec3 n = vec3(0.0);
	if (sky == 0u) {
		vec2 oct = vec2(qx, qy) / 63.0 * 2.0 - 1.0;
		n = vec3(oct, 1.0 - abs(oct.x) - abs(oct.y));
		if (n.z < 0.0) n.xy = (1.0 - abs(n.yx)) * mix(vec2(-1.0), vec2(1.0), greaterThanEqual(n.xy, vec2(0.0)));
		n = normalize(n);
	}
	return SrGiRes(a.xyz, b.xyz, a.w, float((meta >> 18u) & 31u), n, validMetadata ? float(meta & 63u) : 63.0, nonReusable);
}
float srLum(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

// contribution f(y) at (pos, N) = Lo * cos / pi
vec3 srGiContribution(SrGiRes r, vec3 pos, vec3 N) {
	vec3 d = r.hit - vec3(srOrigin.xyz) - pos;
	float d2 = dot(d, d);
	if (d2 < 1e-8) return vec3(0.0);
	float cosv = max(dot(N, d * inversesqrt(d2)), 0.0);
	return r.Lo * (cosv * 0.31830988618);
}
// Reservoir proposal target includes the destination receiver's linear RGB diffuse albedo.
 // The stored contribution remains unalbedoed because deferred5 applies receiver albedo once
 // after GI reconstruction. This changes candidate probabilities without changing the estimator.
float srGiTarget(SrGiRes r, vec3 pos, vec3 N, vec3 receiverAlbedo) {
	return srLum(srGiContribution(r, pos, N) * max(receiverAlbedo, vec3(0.0)));
}

float srGiJacobian(SrGiRes r, vec3 sourceWorld, vec3 targetWorld) {
	if (dot(r.hitNormal, r.hitNormal) < 0.5) return 1.0;
	vec3 oldV = sourceWorld - r.hit, newV = targetWorld - r.hit;
	float oldD2 = dot(oldV, oldV), newD2 = dot(newV, newV);
	if (oldD2 < 1e-6 || newD2 < 1e-6) return 0.0;
	float oldCos = dot(r.hitNormal, oldV * inversesqrt(oldD2));
	float newCos = dot(r.hitNormal, newV * inversesqrt(newD2));
	if (oldCos <= 0.0 || newCos <= 0.0) return 0.0;
	// Exact area-measure conversion. Clamping this ratio changes the target
	// distribution and biases the reused GI estimator (especially near grazing hits).
	float J = (newCos / newD2) / (oldCos / oldD2);
	// Reject non-finite ratios and numerical blow-ups. Do not clamp ordinary Jacobians:
	// clamping the area conversion biases reused GI.
	if (isnan(J) || isinf(J) || !(J > 0.0) || J > 1.0e6) return 0.0;
	return J;
}

struct SrGiAcc { SrGiRes y; float wSum; float M; };

void srGiAccAdd(inout SrGiAcc a, SrGiRes cand, float w, float m) {
	if (isnan(w) || isinf(w) || isnan(m) || isinf(m) || !(w > 0.0) || !(m > 0.0)) return;
	a.wSum += w; a.M += m;
	if (srRand() * a.wSum < w) a.y = cand;
}
#endif
