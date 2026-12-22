#include "/lib/Head/CoreAttributes.inc"
uniform vec2 taaOffset;

out vec2 texcoord;
out vec3 glintViewPos;
out vec3 glintViewNormal;

#include "/Settings.glsl"

void main() {
    gl_Position = projectionMatrix * modelViewMatrix * vec4(vaPosition + chunkOffset, 1.0);

    #ifdef TAA_ENABLED
        gl_Position.xy += taaOffset * gl_Position.w;
    #endif

    texcoord = mat2(textureMatrix) * vec4(vaUV0, 0.0, 1.0).xy + textureMatrix[3].xy;
    vec4 viewPos = modelViewMatrix * vec4(vaPosition + chunkOffset, 1.0);
    glintViewPos = viewPos.xyz;
    glintViewNormal = normalize(srGetNormalTransform() * vaNormal);
}
