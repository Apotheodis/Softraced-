// Bounded world-space reflection lookup over the uploaded Softraced voxel grid.
// The host reflection pass owns material sampling, camera transforms and fallback shading.
#ifndef SR_REFLECTIONS_INCLUDED
#define SR_REFLECTIONS_INCLUDED

#ifndef SR_REFLECTION_QUALITY
    #define SR_REFLECTION_QUALITY 2
#endif

float srReflectionMaxDistance() {
    float maxDist = float(SR_REFLECTION_DISTANCE);
    #if SR_REFLECTION_QUALITY == 0
        return min(maxDist, 32.0);
    #elif SR_REFLECTION_QUALITY == 1
        return min(maxDist, 64.0);
    #else
        return maxDist;
    #endif
}

float srReflectionMaxRoughness() {
    #if SR_REFLECTION_QUALITY == 0
        return 0.35;
    #elif SR_REFLECTION_QUALITY == 1
        return 0.60;
    #else
        return 1.0;
    #endif
}

bool srTraceWorldReflectionForRoughness(vec3 localSurfacePos, vec3 worldRayDir, vec3 worldNormal,
                                        float roughness, SrSky sky, out vec3 radiance, out float rayDistance) {
    radiance = vec3(0.0);
    rayDistance = 0.0;
    if (!srActive() || !(roughness <= srReflectionMaxRoughness())) return false;

    vec3 rayOrigin = localSurfacePos + worldNormal * 0.02;
    vec3 rayDir = normalize(worldRayDir);
    srSeed(uvec2(ivec2(gl_FragCoord.xy)), uint(frameCounter));
    SrHit hit = srTrace(rayOrigin, rayDir, srReflectionMaxDistance());
    if (!hit.hit || all(equal(hit.normal, ivec3(0)))) return false;

    vec3 hitPos = rayOrigin + rayDir * hit.t;
    radiance = srTransmittance(rayOrigin, hitPos) * srShadeHit(hit, hitPos, sky, SR_LIGHT_SCALE);
    rayDistance = hit.t;
    return true;
}

bool srTraceWorldReflection(vec3 localSurfacePos, vec3 worldRayDir, vec3 worldNormal, SrSky sky,
                            out vec3 radiance, out float rayDistance) {
    return srTraceWorldReflectionForRoughness(localSurfacePos, worldRayDir, worldNormal, 0.0, sky, radiance, rayDistance);
}

#endif
