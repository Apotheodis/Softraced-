#include "/lib/Head/CoreAttributes.inc"
uniform vec2 taaOffset;
uniform sampler2D lightmap;
uniform float sunAngle;

out vec4 tint;
out vec2 texcoord;
out vec2 particleLightmap;

void main() {
    vec2 lightmapCoord = clamp(vec4(vaUV2, 0.0, 1.0).xy * (1.0 / 256.0) + (0.5 / 16.0), vec2(0.5 / 16.0), vec2(15.5 / 16.0));
    vec3 particleLight = max(vec3(0.002), texture2D(lightmap, lightmapCoord).rgb);
    tint = vec4(vaColor.rgb * particleLight, vaColor.a);
    particleLightmap = clamp(vec4(vaUV2, 0.0, 1.0).xy * (1.0 / 240.0), 0.0, 1.0);
    texcoord = mat2(textureMatrix) * vec4(vaUV0, 0.0, 1.0).xy + textureMatrix[3].xy;
    gl_Position = projectionMatrix * modelViewMatrix * vec4(vaPosition + chunkOffset, 1.0);

    #ifdef TAA_ENABLED
        gl_Position.xy += taaOffset * gl_Position.w;
    #endif
}
