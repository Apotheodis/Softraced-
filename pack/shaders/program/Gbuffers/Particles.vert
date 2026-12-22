#include "/lib/Head/CoreAttributes.inc"
uniform vec2 taaOffset;

#include "/Settings.glsl"

out vec4 tint;
out vec2 texcoord;
out vec2 lightmap;
out vec3 flatNormal;

void main() {
    tint = vaColor;
    texcoord = mat2(textureMatrix) * vec4(vaUV0, 0.0, 1.0).xy + textureMatrix[3].xy;
    lightmap = clamp(vec4(vaUV2, 0.0, 1.0).xy * (1.0 / 240.0), 0.0, 1.0);

    vec3 viewNormal = srGetNormalTransform() * vaNormal;
    flatNormal = dot(viewNormal, viewNormal) > 1e-8 ? normalize(viewNormal) : vec3(0.0, 0.0, 1.0);

    vec4 viewPos = modelViewMatrix * vec4(vaPosition + chunkOffset, 1.0);
    gl_Position = projectionMatrix * viewPos;

    #ifdef TAA_ENABLED
        gl_Position.xy += taaOffset * gl_Position.w;
    #endif
}
