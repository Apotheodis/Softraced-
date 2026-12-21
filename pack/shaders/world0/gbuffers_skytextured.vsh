#version 450 core
#include "/lib/Head/CoreAttributes.inc"

uniform vec2 taaOffset;

flat out vec3 tint;
out vec2 texcoord;

#include "/Settings.glsl"

void main() {
	gl_Position = projectionMatrix * modelViewMatrix * vec4(vaPosition + chunkOffset, 1.0);

#ifdef TAA_ENABLED
	gl_Position.xy += taaOffset * gl_Position.w;
#endif

	tint = vaColor.rgb;
	
	texcoord = mat2(textureMatrix) * vec4(vaUV0, 0.0, 1.0).xy + textureMatrix[3].xy;
}