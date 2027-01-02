// Softraced voxel tracer. Mirrors dev.softraced.core.VoxelTracer (verified by PackedTracerMirror in the Java tests).
// All positions are GRID-LOCAL (world position minus srOrigin).
#ifndef SR_TRACE_INCLUDED
#define SR_TRACE_INCLUDED
#include "/softraced/sr_buffers.glsl"

#define SR_KIND_AIR 0u
#define SR_KIND_OPAQUE 1u
#define SR_KIND_TRANSLUCENT 2u
#define SR_KIND_PARTIAL 3u
#define SR_MAX_STEPS 768

bool srInWindow(ivec3 v) { return all(greaterThanEqual(v, ivec3(0))) && all(lessThan(v, SR_WINDOW)); }

// One representable float step preserves exact edge/corner ties without merging distinct crossings.
float srDdaTieEpsilon(float t) {
    float a = abs(t);
    return uintBitsToFloat(floatBitsToUint(a) + 1u) - a;
}

int srSlotOf(ivec3 v) {                      // pool slot of the brick containing v, or -1
    ivec3 b = v >> 3;
    return srBrickIndex[(b.z * SR_BRICKS.y + b.y) * SR_BRICKS.x + b.x] - 1;
}

uint srKind(ivec3 v, int slot) {
    ivec3 l = v & 7;
    int bit = (l.z * 8 + l.y) * 8 + l.x;
    uint m = 1u << uint(bit & 31);
    if ((srOccupancy[slot * 48 + (bit >> 5)] & m) != 0u) return SR_KIND_OPAQUE;
    if ((srOccupancy[slot * 48 + 16 + (bit >> 5)] & m) != 0u) return SR_KIND_TRANSLUCENT;
    if ((srOccupancy[slot * 48 + 32 + (bit >> 5)] & m) != 0u) return SR_KIND_PARTIAL;
    return SR_KIND_AIR;
}


bool srShapeBit(uint shape, ivec3 c) {
    if (any(lessThan(c, ivec3(0))) || any(greaterThanEqual(c, ivec3(16)))) return false;
    int bit = (c.z * 16 + c.y) * 16 + c.x;
    return ((srShapes[shape * uint(SR_SHAPE_STRIDE) + 4u + uint(bit >> 5)] >> uint(bit & 31)) & 1u) != 0u;
}

// Sub-voxel (16^3) traversal inside block v for the ray part [tEnter, tExit]. Returns hit distance or -1.
// n: in = normal of the entered block face, out = normal of the hit sub-voxel face. Mirrors VoxelTracer.partialHit.
float srPartialHit(uint shape, vec3 o, vec3 d, ivec3 v, float tEnter, float tExit, inout ivec3 n) {
    vec3 p = clamp((o + d * tEnter - vec3(v)) * 16.0, vec3(0.0), vec3(15.999999));
    ivec3 c = ivec3(floor(p));
    ivec3 stp = ivec3(sign(d));
    vec3 tDelta = abs(1.0 / d) / 16.0;
    vec3 tMax = tEnter + mix(p - vec3(c), vec3(c) + 1.0 - p, greaterThan(d, vec3(0.0))) * tDelta;
    float t = tEnter;
    for (int i = 0; i < 64; i++) {
        if (srShapeBit(shape, c)) return t;
        // Near the ray origin, probe the midpoint of the first sub-voxel segment so a
        // thin partial slab that starts just past the entry face is not skipped by the
        // coarser first DDA step. Later steps keep the existing sub-voxel spacing.
        if (i == 0) {
            float firstNext = min(min(tMax.x, tMax.y), tMax.z);
            float midT = 0.5 * (tEnter + min(firstNext, tExit));
            if (midT > tEnter && midT < tExit) {
                vec3 pm = clamp((o + d * midT - vec3(v)) * 16.0, vec3(0.0), vec3(15.999999));
                if (srShapeBit(shape, ivec3(floor(pm)))) return midT;
            }
        }
        float nextT = min(min(tMax.x, tMax.y), tMax.z);
        float tieEpsilon = srDdaTieEpsilon(nextT);
        bvec3 crossed = lessThanEqual(tMax, vec3(nextT + tieEpsilon));
        t = nextT;
        n = ivec3(0);
        for (int ax = 0; ax < 3; ax++) {
            if (crossed[ax]) { c[ax] += stp[ax]; tMax[ax] = (float(v[ax]) + (d[ax] > 0.0 ? float(c[ax] + 1) : float(c[ax])) / 16.0 - o[ax]) / d[ax]; n[ax] = -stp[ax]; }
        }
        if (t > tExit || any(lessThan(c, ivec3(0))) || any(greaterThanEqual(c, ivec3(16)))) return -1.0;
    }
    return -1.0;
}

uint srKindAt(ivec3 v) {
    int slot = srSlotOf(v);
    return slot < 0 ? SR_KIND_AIR : srKind(v, slot);
}

uint srBlockIdAtSlot(ivec3 v, int slot) {
    ivec3 l = v & 7;
    int idx = (l.z * 8 + l.y) * 8 + l.x;
    return (srBlockIds[slot * 256 + (idx >> 1)] >> uint((idx & 1) * 16)) & 0xFFFFu;
}

uint srBlockId(ivec3 v) {
    int slot = srSlotOf(v);
    return slot < 0 ? 0u : srBlockIdAtSlot(v, slot);
}

// Secondary-ray origin for GI bounces and hit-surface shadow rays.
// The usual 0.02-block normal offset is kept unless it crosses a voxel boundary into
// solid geometry, or crosses a corner (two or more axes). Either case can start the
// next ray on the far side of a thin one-block wall, which leaks light through it.
// Pulling the origin back keeps it on the lit side. Primary receiver origins are
// unchanged so the ReSTIR GI proposal PDF stays tied to local + Ng * 0.02.
vec3 srSecondaryOrigin(vec3 pos, vec3 N) {
    float nLen2 = dot(N, N);
    vec3 n = nLen2 > 1e-8 ? N * inversesqrt(nLen2) : vec3(0.0, 1.0, 0.0);
    vec3 o = pos + n * 0.02;
    ivec3 surfaceCell = ivec3(floor(pos - n * 1.0e-3));
    ivec3 originCell = ivec3(floor(o));
    if (all(equal(originCell, surfaceCell))) return o;
    ivec3 delta = abs(originCell - surfaceCell);
    int axes = delta.x + delta.y + delta.z;
    bool solid = false;
    if (srInWindow(originCell)) {
        uint k = srKindAt(originCell);
        solid = (k == SR_KIND_OPAQUE || k == SR_KIND_PARTIAL);
    }
    if (solid || axes > 1) {
        vec3 pulled = pos + n * 0.002;
        ivec3 pulledCell = ivec3(floor(pulled));
        if (solid && any(notEqual(pulledCell, surfaceCell))) pulled = pos + n * 2.0e-4;
        return pulled;
    }
    return o;
}

// Beer-Lambert attenuation through one stained-glass / translucent voxel.
// colorOpacity.rgb is the filter colour and .a the opacity. A one-block axis-aligned
// crossing matches the previous mix(1, colour, opacity); longer diagonal segments
// absorb more, and the result stays finite because the filter is clamped away from 0.
vec3 srGlassBeerLambert(vec4 colorOpacity, float segmentLength) {
    vec3 filterColour = mix(vec3(1.0), clamp(colorOpacity.rgb, vec3(0.0), vec3(1.0)), clamp(colorOpacity.a, 0.0, 1.0));
    vec3 sigma = -log(max(filterColour, vec3(1.0e-3)));
    return exp(-sigma * max(segmentLength, 0.0));
}

struct SrWaterInterfaceHit { bool hit; bool enteringWater; vec3 position; vec3 normal; float t; uint blockId; };

bool srWaterBlockId(ivec3 v, out uint blockId) {
    blockId = 0u;
    if (!srInWindow(v)) return false;
    int slot = srSlotOf(v);
    if (slot < 0 || srKind(v, slot) != SR_KIND_TRANSLUCENT) return false;
    blockId = srBlockIdAtSlot(v, slot);
    return srPalette[blockId & 0xFFFu].colorOpacity.a < 0.0;
}

bool srWaterVoxel(ivec3 v) {
    uint blockId;
    return srWaterBlockId(v, blockId);
}

float srFluidHeightFromBlockId(uint blockId) {
    uint q = (blockId >> 12u) & 15u;
    return q == 0u ? 1.0 : float(q) / 15.0;
}

float srFluidCornerHeight(ivec3 v, uint fluidId, float fallbackHeight, int cornerX, int cornerZ) {
    float sum = 0.0;
    float count = 0.0;
    for (int dz = -1; dz <= 0; dz++) for (int dx = -1; dx <= 0; dx++) {
        ivec3 n = v + ivec3(cornerX + dx, 0, cornerZ + dz);
        uint neighborBlockId;
        if (!srWaterBlockId(n, neighborBlockId) || (neighborBlockId & 0xFFFu) != fluidId) continue;
        ivec3 above = n + ivec3(0, 1, 0);
        uint aboveBlockId;
        if (srWaterBlockId(above, aboveBlockId) && (aboveBlockId & 0xFFFu) == fluidId) return 1.0;
        float h = srFluidHeightFromBlockId(neighborBlockId);
        if (h >= 0.8) return 1.0;
        sum += h;
        count += 1.0;
    }
    return count > 0.0 ? sum / count : fallbackHeight;
}

vec4 srFluidSurfaceCorners(ivec3 v, uint blockId) {
    uint fluidId = blockId & 0xFFFu;
    float fallbackHeight = srFluidHeightFromBlockId(blockId);
    return vec4(srFluidCornerHeight(v, fluidId, fallbackHeight, 0, 0),
                srFluidCornerHeight(v, fluidId, fallbackHeight, 1, 0),
                srFluidCornerHeight(v, fluidId, fallbackHeight, 0, 1),
                srFluidCornerHeight(v, fluidId, fallbackHeight, 1, 1));
}

float srFluidSurfaceHeight(vec4 corners, ivec3 v, vec3 p) {
    float u = clamp(p.x - float(v.x), 0.0, 1.0);
    float w = clamp(p.z - float(v.z), 0.0, 1.0);
    return mix(mix(corners.x, corners.y, u), mix(corners.z, corners.w, u), w);
}

vec3 srFluidSurfaceNormal(vec4 corners, ivec3 v, vec3 p) {
    float u = clamp(p.x - float(v.x), 0.0, 1.0);
    float w = clamp(p.z - float(v.z), 0.0, 1.0);
    float dhdx = mix(corners.y - corners.x, corners.w - corners.z, w);
    float dhdz = mix(corners.z - corners.x, corners.w - corners.y, u);
    return normalize(vec3(-dhdx, 1.0, -dhdz));
}

bool srFluidSurfaceIntersection(vec4 corners, ivec3 v, vec3 o, vec3 d, float minT, float maxT, out float hitT) {
    float h00 = corners.x, h10 = corners.y, h01 = corners.z, h11 = corners.w;
    float ax = h10 - h00, az = h01 - h00, axz = h11 - h10 - h01 + h00;
    float x0 = o.x - float(v.x), z0 = o.z - float(v.z);
    float a = -axz * d.x * d.z;
    float b = d.y - ax * d.x - az * d.z - axz * (x0 * d.z + z0 * d.x);
    float c = o.y - float(v.y) - h00 - ax * x0 - az * z0 - axz * x0 * z0;
    hitT = maxT;
    if (abs(a) < 1e-8) {
        if (abs(b) < 1e-8) return false;
        float root = -c / b;
        if (root >= minT - 1e-5 && root <= maxT + 1e-5) { hitT = root; return true; }
        return false;
    }
    float disc = b * b - 4.0 * a * c;
    if (disc < 0.0) return false;
    float s = sqrt(max(disc, 0.0));
    float q = -0.5 * (b + (b >= 0.0 ? s : -s));
    float r0 = abs(q) < 1e-12 ? -b / (2.0 * a) : q / a;
    float r1 = abs(q) < 1e-12 ? r0 : c / q;
    bool valid0 = r0 >= minT - 1e-5 && r0 <= maxT + 1e-5;
    bool valid1 = r1 >= minT - 1e-5 && r1 <= maxT + 1e-5;
    if (!valid0 && !valid1) return false;
    hitT = valid0 && valid1 ? min(r0, r1) : (valid0 ? r0 : r1);
    return true;
}

bool srWaterAt(ivec3 v, vec3 p) {
    uint blockId;
    if (!srWaterBlockId(v, blockId)) return false;
    return p.y < float(v.y) + srFluidSurfaceHeight(srFluidSurfaceCorners(v, blockId), v, p);
}

bool srWaterAtCorners(ivec3 v, vec3 p, vec4 corners) {
    return p.y < float(v.y) + srFluidSurfaceHeight(corners, v, p);
}

// Finds the first air/water voxel boundary. Solid and non-water translucent
// materials terminate the search; their interfaces are not treated as water.
// Finds the first air/water interface, including the actual top surface inside a voxel.
SrWaterInterfaceHit srTraceWaterInterface(vec3 o, vec3 dir, float maxT) {
    SrWaterInterfaceHit h;
    h.hit = false; h.enteringWater = false; h.position = vec3(0.0); h.normal = vec3(0.0); h.t = maxT; h.blockId = 0u;
    vec3 d = normalize(dir);
    d = mix(d, vec3(1e-7), lessThan(abs(d), vec3(1e-7)));
    ivec3 v = ivec3(floor(o));
    if (!srInWindow(v)) return h;
    uint startKind = srKindAt(v);
    if (startKind == SR_KIND_OPAQUE || startKind == SR_KIND_PARTIAL) return h;
    uint currentBlockId;
    bool currentWaterVoxel = srWaterBlockId(v, currentBlockId);
    vec4 currentFluidCorners = currentWaterVoxel ? srFluidSurfaceCorners(v, currentBlockId) : vec4(0.0);
    bool wasWater = currentWaterVoxel && srWaterAtCorners(v, o, currentFluidCorners);
    ivec3 stp = ivec3(sign(d));
    vec3 tDelta = abs(1.0 / d);
    vec3 tMax = mix(o - vec3(v), vec3(v) + 1.0 - o, greaterThan(d, vec3(0.0))) * tDelta;
    float t = 0.0;
    for (int i = 0; i < SR_MAX_STEPS && t < maxT; i++) {
        float nextT = min(min(tMax.x, tMax.y), tMax.z);
        if (nextT > maxT) return h;
        float eps = srDdaTieEpsilon(nextT);
        if (currentWaterVoxel) {
            float surfaceT;
            if (srFluidSurfaceIntersection(currentFluidCorners, v, o, d, t, min(nextT - eps, maxT), surfaceT)) {
                vec3 surfacePosition = o + d * surfaceT;
                bool beforeSurface = srWaterAtCorners(v, o + d * (surfaceT - 1e-5), currentFluidCorners);
                bool afterSurface = srWaterAtCorners(v, o + d * (surfaceT + 1e-5), currentFluidCorners);
                if (beforeSurface != afterSurface) {
                    h.hit = true;
                    h.enteringWater = !beforeSurface && afterSurface;
                    h.t = surfaceT;
                    h.position = surfacePosition;
                    h.normal = srFluidSurfaceNormal(currentFluidCorners, v, surfacePosition);
                    if (dot(d, h.normal) > 0.0) h.normal = -h.normal;
                    h.blockId = currentBlockId;
                    return h;
                }
            }
        }
        bvec3 crossed = lessThanEqual(tMax, vec3(nextT + eps));
        vec3 n = vec3(0.0);
        if (crossed.x) n.x = -float(stp.x);
        if (crossed.y) n.y = -float(stp.y);
        if (crossed.z) n.z = -float(stp.z);
        t = nextT;
        for (int ax = 0; ax < 3; ax++) {
            if (crossed[ax]) { v[ax] += stp[ax]; float boundary = stp[ax] > 0 ? float(v[ax] + 1) : float(v[ax]); tMax[ax] = (boundary - o[ax]) / d[ax]; }
        }
        if (!srInWindow(v)) return h;
        uint kind = srKindAt(v);
        if (kind == SR_KIND_OPAQUE || kind == SR_KIND_PARTIAL) return h;
        uint nextBlockId;
        bool nextWaterVoxel = srWaterBlockId(v, nextBlockId);
        vec4 nextFluidCorners = nextWaterVoxel ? srFluidSurfaceCorners(v, nextBlockId) : vec4(0.0);
        bool isWater = nextWaterVoxel && srWaterAtCorners(v, o + d * (t + 1e-5), nextFluidCorners);
        if (isWater != wasWater) {
            h.hit = true;
            h.enteringWater = !wasWater && isWater;
            h.t = t;
            h.position = o + d * t;
            h.normal = normalize(n); // oriented toward the incident medium
            h.blockId = nextBlockId;
            return h;
        }
        wasWater = isWater;
        currentWaterVoxel = nextWaterVoxel;
        currentFluidCorners = nextFluidCorners;
    }
    return h;
}

float srWaterRefractiveIndex(uint blockId) {
    float paletteAlpha = srPalette[blockId & 0xFFF].colorOpacity.a;
    if (paletteAlpha < -1.0) return -paletteAlpha; // per-fluid IOR override encoded as negative alpha magnitude
#ifdef WATER_REFRACT_IOR
    return max(float(WATER_REFRACT_IOR), 1.0e-3);
#else
    return 1.333;
#endif
}

float srWaterInterfaceReflectance(float cosTheta, bool enteringWater, uint blockId) {
    float cosI = clamp(cosTheta, 0.0, 1.0);
    float waterIor = srWaterRefractiveIndex(blockId);
    float n1 = enteringWater ? 1.0 : waterIor;
    float n2 = enteringWater ? waterIor : 1.0;
    float eta = n1 / n2;
    float sinT2 = eta * eta * max(0.0, 1.0 - cosI * cosI);
    if (sinT2 >= 1.0) return 1.0; // total internal reflection
    float cosT = sqrt(max(0.0, 1.0 - sinT2));
    float rs = (n1 * cosI - n2 * cosT) / (n1 * cosI + n2 * cosT);
    float rp = (n2 * cosI - n1 * cosT) / (n2 * cosI + n1 * cosT);
    return 0.5 * (rs * rs + rp * rp);
}

float srWaterInterfaceTransmission(float cosTheta, bool enteringWater, uint blockId) {
    return 1.0 - srWaterInterfaceReflectance(cosTheta, enteringWater, blockId);
}

struct SrHit { bool hit; ivec3 voxel; ivec3 normal; float t; };

// Opaque-only closest hit. Starting inside an opaque voxel is a hit at t = 0 (same as the CPU reference).
SrHit srTrace(vec3 o, vec3 dir, float maxT) {
    SrHit h; h.hit = false; h.voxel = ivec3(0); h.normal = ivec3(0); h.t = maxT;
    vec3 d = mix(dir, vec3(1e-7), lessThan(abs(dir), vec3(1e-7)));
    ivec3 v = ivec3(floor(o));
    ivec3 stp = ivec3(sign(d));
    vec3 tDelta = abs(1.0 / d);
    vec3 tMax = mix(o - vec3(v), vec3(v) + 1.0 - o, greaterThan(d, vec3(0.0))) * tDelta;
    ivec3 n = ivec3(0);
    float t = 0.0;
    bool wasInside = false;
    for (int i = 0; i < SR_MAX_STEPS && t <= maxT; i++) {
        bool inside = srInWindow(v);
        if (!inside && wasInside) return h;                       // left the window
        wasInside = wasInside || inside;
        bool skipEmptyBrick = true;
        if (inside) {
            int slot = srSlotOf(v);
            if (slot >= 0) {
                skipEmptyBrick = false;
                uint k = srKind(v, slot);
                if (k == SR_KIND_OPAQUE) { h.hit = true; h.voxel = v; h.normal = n; h.t = t; return h; }
                if (k == SR_KIND_PARTIAL) {
                    ivec3 hn = n;
                    float th = srPartialHit(srBlockIdAtSlot(v, slot), o, d, v, t, min(min(tMax.x, tMax.y), tMax.z), hn);
                    if (th >= 0.0 && th <= maxT) { h.hit = true; h.voxel = v; h.normal = hn; h.t = th; return h; }
                }
            }
        }
        ivec3 brick = v >> 3;
        do {                                                       // inside an empty brick: ALU-only stepping, no memory reads
            float nextT = min(min(tMax.x, tMax.y), tMax.z);
            float tieEpsilon = srDdaTieEpsilon(nextT);
            bvec3 crossed = lessThanEqual(tMax, vec3(nextT + tieEpsilon));
            t = nextT;
            n = ivec3(0);
            for (int ax = 0; ax < 3; ax++) {
                if (crossed[ax]) { v[ax] += stp[ax]; tMax[ax] = (d[ax] > 0.0 ? float(v[ax] + 1) - o[ax] : o[ax] - float(v[ax])) * tDelta[ax]; n[ax] = -stp[ax]; }
            }
            i++;
            if (t > maxT) return h;
        } while (skipEmptyBrick && (v >> 3) == brick && i < SR_MAX_STEPS);
    }
    return h;
}

// Combined opaque-hit and first-water-interface traversal for ReSTIR GI fresh
// samples. It mirrors srTrace for opaque geometry while returning the nearest
// air/water interface before that hit (matching srTraceWaterInterface's
// termination at opaque/partial voxels and outside-grid starts).
struct SrTraceWaterHit {
    bool hit;
    ivec3 voxel;
    ivec3 normal;
    float t;
    bool waterHit;
    SrWaterInterfaceHit water;
};

SrTraceWaterHit srTraceWaterOrOpaque(vec3 o, vec3 dir, float maxT) {
    SrTraceWaterHit h;
    h.hit = false; h.voxel = ivec3(0); h.normal = ivec3(0); h.t = maxT;
        h.waterHit = false;
        h.water.hit = false; h.water.enteringWater = false; h.water.position = vec3(0.0); h.water.normal = vec3(0.0); h.water.t = maxT; h.water.blockId = 0u;
    vec3 d = mix(dir, vec3(1e-7), lessThan(abs(dir), vec3(1e-7)));
    ivec3 v = ivec3(floor(o));
    bool waterSearch = srInWindow(v);
    ivec3 stp = ivec3(sign(d));
    vec3 tDelta = abs(1.0 / d);
    vec3 tMax = mix(o - vec3(v), vec3(v) + 1.0 - o, greaterThan(d, vec3(0.0))) * tDelta;
    ivec3 n = ivec3(0);
    float t = 0.0;
    bool wasInside = false;
    bool waterStateKnown = false;
    bool wasWater = false;
    for (int i = 0; i < SR_MAX_STEPS && t <= maxT; i++) {
        bool inside = srInWindow(v);
        if (!inside && wasInside) return h;
        wasInside = wasInside || inside;
        bool skipEmptyBrick = true;
        uint kind = SR_KIND_AIR;
        uint cellBlockId = 0u;
        bool waterVoxel = false;
        vec4 fluidCorners = vec4(0.0);
        if (inside) {
            int slot = srSlotOf(v);
            if (slot >= 0) {
                skipEmptyBrick = false;
                kind = srKind(v, slot);
                if (kind == SR_KIND_OPAQUE) { h.hit = true; h.voxel = v; h.normal = n; h.t = t; return h; }
                if (kind == SR_KIND_PARTIAL) {
                    ivec3 hn = n;
                    float th = srPartialHit(srBlockIdAtSlot(v, slot), o, d, v, t, min(min(tMax.x, tMax.y), tMax.z), hn);
                    if (th >= 0.0 && th <= maxT) { h.hit = true; h.voxel = v; h.normal = hn; h.t = th; return h; }
                    waterSearch = false;
                }
                if (kind == SR_KIND_TRANSLUCENT) {
                    cellBlockId = srBlockIdAtSlot(v, slot);
                    waterVoxel = srPalette[cellBlockId & 0xFFFu].colorOpacity.a < 0.0;
                    if (waterVoxel && waterSearch) fluidCorners = srFluidSurfaceCorners(v, cellBlockId);
                }
            }
        }
        if (waterSearch) {
            vec3 waterProbe = waterStateKnown ? o + d * (t + 1e-5) : o;
            bool isWater = waterVoxel && srWaterAtCorners(v, waterProbe, fluidCorners);
            if (!waterStateKnown) {
                wasWater = isWater;
                waterStateKnown = true;
            } else if (isWater != wasWater) {
                h.waterHit = true;
                h.water.hit = true;
                h.water.enteringWater = !wasWater && isWater;
                h.water.t = t;
                h.water.position = o + d * t;
                h.water.normal = normalize(vec3(n));
                return h;
            }
            wasWater = isWater;
            if (waterVoxel) {
                float nextT = min(min(tMax.x, tMax.y), tMax.z);
                float eps = srDdaTieEpsilon(nextT);
                float surfaceT;
                if (srFluidSurfaceIntersection(fluidCorners, v, o, d, t, min(nextT - eps, maxT), surfaceT)) {
                    bool beforeSurface = srWaterAtCorners(v, o + d * (surfaceT - 1e-5), fluidCorners);
                    bool afterSurface = srWaterAtCorners(v, o + d * (surfaceT + 1e-5), fluidCorners);
                    if (beforeSurface != afterSurface) {
                        float hitT = max(surfaceT, 0.0);
                        h.waterHit = true;
                        h.water.hit = true;
                        h.water.enteringWater = !beforeSurface && afterSurface;
                        h.water.t = hitT;
                        h.water.position = o + d * hitT;
                        h.water.normal = srFluidSurfaceNormal(fluidCorners, v, h.water.position);
                        if (dot(d, h.water.normal) > 0.0) h.water.normal = -h.water.normal;
                        return h;
                    }
                }
            }
        }
        ivec3 brick = v >> 3;
        do {
            float nextT = min(min(tMax.x, tMax.y), tMax.z);
            float tieEpsilon = srDdaTieEpsilon(nextT);
            bvec3 crossed = lessThanEqual(tMax, vec3(nextT + tieEpsilon));
            t = nextT;
            n = ivec3(0);
            for (int ax = 0; ax < 3; ax++) {
                if (crossed[ax]) { v[ax] += stp[ax]; tMax[ax] = (d[ax] > 0.0 ? float(v[ax] + 1) - o[ax] : o[ax] - float(v[ax])) * tDelta[ax]; n[ax] = -stp[ax]; }
            }
            i++;
            if (t > maxT) return h;
        } while (skipEmptyBrick && (v >> 3) == brick && i < SR_MAX_STEPS);
    }
    return h;
}

// 0 = opaque; 1 = first translucent boundary only; 2 = tint every translucent voxel.
// Mode 1 is a low-cost approximation: the current grid stores one material entry per block.
#ifndef SR_TRANSPARENCY_MODE
    #define SR_TRANSPARENCY_MODE 2
#endif

// Light transmittance from a to b. The voxels holding a and b are ignored.
vec3 srTransmittance(vec3 a, vec3 b) {
    vec3 dv = b - a;
    float len = length(dv);
    if (len < 1e-5) return vec3(1.0);
    vec3 d = dv / len;
    d = mix(d, vec3(1e-7), lessThan(abs(d), vec3(1e-7)));
    ivec3 v = ivec3(floor(a)), vEnd = ivec3(floor(b));
    ivec3 v0 = v;
    ivec3 stp = ivec3(sign(d));
    vec3 tDelta = abs(1.0 / d);
    vec3 tMax = mix(a - vec3(v), vec3(v) + 1.0 - a, greaterThan(d, vec3(0.0))) * tDelta;
    vec3 tint = vec3(1.0);
    float t = 0.0;
    ivec3 nn = ivec3(0);
    bool wasInside = false;
    bool translucentSeen = false;
    // Track the medium at the ray origin, not at the first water voxel visited.
    // Otherwise a ray entering water horizontally is mistaken for a ray already
    // inside water and the side-entry Fresnel transmission is skipped.
    bool insideWater = srWaterAt(v0, a + d * 1e-5);
    uint insideWaterBlockId = insideWater ? (srBlockId(v0) & 0xFFFu) : 0u;
    float entryCosTheta = 1.0;
    for (int i = 0; i < SR_MAX_STEPS && t <= len; i++) {
        bool inside = srInWindow(v);
        if (!inside && wasInside) break;
        wasInside = wasInside || inside;
        float nextT = min(min(tMax.x, tMax.y), tMax.z);
        float tieEpsilon = srDdaTieEpsilon(nextT);
        bvec3 crossed = lessThanEqual(tMax, vec3(nextT + tieEpsilon));
        uint kind = SR_KIND_AIR;
        int slot = -1;
        uint cellBlockId = 0u;
        SrPalEntry cellPalette = srPalette[0];
        if (inside) {
            slot = srSlotOf(v);
            if (slot < 0) {
                // An unallocated 8^3 brick contains no occupied voxels; DDA-skip it
                // while preserving simultaneous edge/corner crossings.
                ivec3 emptyBrick = v >> 3;
                do {
                    float emptyCrossingCount = float(crossed.x) + float(crossed.y) + float(crossed.z);
                    if (emptyCrossingCount > 0.0) {
                        float emptyCosineNumerator = (crossed.x ? abs(d.x) : 0.0)
                                + (crossed.y ? abs(d.y) : 0.0) + (crossed.z ? abs(d.z) : 0.0);
                        entryCosTheta = min(1.0, emptyCosineNumerator * inversesqrt(emptyCrossingCount));
                    }
                    t = nextT;
                    nn = ivec3(0);
                    for (int ax = 0; ax < 3; ax++) {
                        if (crossed[ax]) { v[ax] += stp[ax]; tMax[ax] = (d[ax] > 0.0 ? float(v[ax] + 1) - a[ax] : a[ax] - float(v[ax])) * tDelta[ax]; nn[ax] = -stp[ax]; }
                    }
                    i++;
                    if (t > len) return tint;
                    nextT = min(min(tMax.x, tMax.y), tMax.z);
                    tieEpsilon = srDdaTieEpsilon(nextT);
                    crossed = lessThanEqual(tMax, vec3(nextT + tieEpsilon));
                } while (all(equal(v >> 3, emptyBrick)) && i < SR_MAX_STEPS);
                continue;
            }
            bool endpointVoxel = v == v0 || v == vEnd;
            kind = srKind(v, slot);
            // Preserve endpoint exclusion for opaque/partial blockers. Water is
            // attenuating media, so its in-voxel segment must still be integrated.
            if (kind == SR_KIND_OPAQUE && !endpointVoxel) return vec3(0.0);
            if (kind == SR_KIND_PARTIAL && !endpointVoxel) {
                float th = srPartialHit(srBlockIdAtSlot(v, slot), a, d, v, t, nextT, nn);
                if (th >= 0.0 && th <= len) return vec3(0.0);
            }
            if (kind == SR_KIND_TRANSLUCENT) {
                // Glass attenuation and water absorption below share this palette entry.
                cellBlockId = srBlockIdAtSlot(v, slot);
                cellPalette = srPalette[cellBlockId & 0xFFFu];
                if (!endpointVoxel && cellPalette.colorOpacity.a >= 0.0) {
                    #if !SR_TRANSPARENCY_MODE
                        return vec3(0.0);
                    #elif !(SR_TRANSPARENCY_MODE - 1)
                        if (!translucentSeen) {
                            tint *= srGlassBeerLambert(cellPalette.colorOpacity, max(min(len, nextT) - t, 0.0));
                            translucentSeen = true;
                        }
                    #else
                        tint *= srGlassBeerLambert(cellPalette.colorOpacity, max(min(len, nextT) - t, 0.0));
                    #endif
                }
            }
        }

        bool waterVoxel = inside && kind == SR_KIND_TRANSLUCENT && cellPalette.colorOpacity.a < 0.0;
        vec4 fluidCorners = waterVoxel ? srFluidSurfaceCorners(v, cellBlockId) : vec4(0.0);
        float segmentEnd = min(len, nextT);
        float surfaceT = segmentEnd;
        bool hasFluidSurface = waterVoxel
                && srFluidSurfaceIntersection(fluidCorners, v, a, d, t, segmentEnd, surfaceT);
        vec3 startPosition = a + d * (t + 1e-5);
        vec3 endPosition = a + d * (segmentEnd - 1e-5);
        bool waterStart = waterVoxel && srWaterAtCorners(v, startPosition, fluidCorners);
        bool waterEnd = waterVoxel && srWaterAtCorners(v, endPosition, fluidCorners);
        vec3 fluidInterfaceNormal = vec3(0.0, 1.0, 0.0);
        float fluidInterfaceCosine = entryCosTheta;
        if (hasFluidSurface) {
            vec3 surfacePosition = a + d * surfaceT;
            fluidInterfaceNormal = srFluidSurfaceNormal(fluidCorners, v, surfacePosition);
            if (dot(d, fluidInterfaceNormal) > 0.0) fluidInterfaceNormal = -fluidInterfaceNormal;
            fluidInterfaceCosine = abs(dot(d, fluidInterfaceNormal));
        }
        if (waterStart != insideWater) {
            float interfaceCosTheta = (all(equal(v, v0)) && hasFluidSurface)
                    ? fluidInterfaceCosine : entryCosTheta;
            bool entering = !insideWater;
            uint interfaceBlockId = entering ? cellBlockId : insideWaterBlockId;
            tint *= srWaterInterfaceTransmission(interfaceCosTheta, entering, interfaceBlockId);
            if (entering) insideWaterBlockId = cellBlockId & 0xFFFu;
            insideWater = waterStart;
        }
        if (waterStart || waterEnd) {
            #if !SR_TRANSPARENCY_MODE
                return vec3(0.0);
            #else
                float segmentStart = t;
                float absorptionEnd = segmentEnd;
                if (!waterStart && waterEnd && hasFluidSurface) segmentStart = max(segmentStart, surfaceT);
                if (waterStart && !waterEnd && hasFluidSurface) absorptionEnd = min(absorptionEnd, surfaceT);
                float segmentLength = max(0.0, absorptionEnd - segmentStart);
                tint *= exp(-max(cellPalette.colorOpacity.rgb, vec3(0.0)) * segmentLength);
            #endif
        }
        if (waterStart != waterEnd) {
            tint *= srWaterInterfaceTransmission(hasFluidSurface ? fluidInterfaceCosine : entryCosTheta, !waterStart, cellBlockId);
            if (waterEnd) insideWaterBlockId = cellBlockId & 0xFFFu;
            insideWater = waterEnd;
        }
        float crossingCount = float(crossed.x) + float(crossed.y) + float(crossed.z);
        if (crossingCount > 0.0) {
            float cosineNumerator = (crossed.x ? abs(d.x) : 0.0)
                    + (crossed.y ? abs(d.y) : 0.0) + (crossed.z ? abs(d.z) : 0.0);
            entryCosTheta = min(1.0, cosineNumerator * inversesqrt(crossingCount));
        }
        t = nextT;
        nn = ivec3(0);
        for (int ax = 0; ax < 3; ax++) {
            if (crossed[ax]) { v[ax] += stp[ax]; tMax[ax] = (d[ax] > 0.0 ? float(v[ax] + 1) - a[ax] : a[ax] - float(v[ax])) * tDelta[ax]; nn[ax] = -stp[ax]; }
        }
    }
    return tint;
}
#endif
