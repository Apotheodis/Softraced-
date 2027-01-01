// Bounded world-space reflection lookup over the uploaded Softraced voxel grid.
// The host reflection pass owns material sampling, camera transforms and fallback shading.
#ifndef SR_REFLECTIONS_INCLUDED
#define SR_REFLECTIONS_INCLUDED

bool srTraceWorldReflection(vec3 localSurfacePos, vec3 worldRayDir, vec3 worldNormal, SrSky sky,
                            out vec3 radiance, out float rayDistance) {
    radiance = vec3(0.0);
    rayDistance = 0.0;
    if (!srActive()) return false;

    vec3 rayOrigin = localSurfacePos + worldNormal * 0.02;
    vec3 rayDir = normalize(worldRayDir);
    srSeed(uvec2(ivec2(gl_FragCoord.xy)), uint(frameCounter));
    SrHit hit = srTrace(rayOrigin, rayDir, float(SR_REFLECTION_DISTANCE));
    if (!hit.hit || all(equal(hit.normal, ivec3(0)))) return false;

    vec3 hitPos = rayOrigin + rayDir * hit.t;
    radiance = srTransmittance(rayOrigin, hitPos) * srShadeHit(hit, hitPos, sky, SR_LIGHT_SCALE);
    rayDistance = hit.t;
    return true;
}

#endif
