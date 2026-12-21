#version 450 core
#include "/lib/Head/CoreAttributes.inc"

out float tint;
out vec2 texcoord;

uniform float frameTimeCounter;
uniform vec3 cameraPosition;
uniform mat4 gbufferModelView;
uniform mat4 gbufferModelViewInverse;

uniform vec2 taaOffset;

void main() {
    tint = vaColor.a;
 	texcoord = mat2(textureMatrix) * vec4(vaUV0, 0.0, 1.0).xy + textureMatrix[3].xy;

	vec4 worldPos = gbufferModelViewInverse * modelViewMatrix * vec4(vaPosition + chunkOffset, 1.0);

    float windPos = dot(worldPos.xyz + cameraPosition, vec3(2.0));
    float wind = fma(sin(windPos + frameTimeCounter * 0.1), 0.25, 0.25);
	const float windAngle = radians(180.0) / 60.0;

    worldPos.xz -= worldPos.y * wind * vec2(cos(windAngle), sin(windAngle));
    gl_Position = projectionMatrix * gbufferModelView * worldPos;

    #ifdef TAA_ENABLED
        gl_Position.xy += taaOffset * gl_Position.w;
    #endif
}