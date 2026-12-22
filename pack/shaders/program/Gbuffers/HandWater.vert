#include "/lib/Head/CoreAttributes.inc"

uniform vec2 taaOffset;
uniform vec2 screenSize;

#ifndef MC_GL_VENDOR_INTEL
	#define attribute in
#endif

attribute vec4 at_tangent;

out vec4 tint;
out vec2 texcoord;
out vec4 viewPos;

out vec2 lightmap;

flat out mat3 tbnMatrix;

#include "/Settings.glsl"

void main() {
	tint = vaColor;
	texcoord = mat2(textureMatrix) * vec4(vaUV0, 0.0, 1.0).xy + textureMatrix[3].xy;

	viewPos = modelViewMatrix * vec4(vaPosition + chunkOffset, 1.0);
	gl_Position = projectionMatrix * viewPos;

    tbnMatrix[2] = normalize(srGetNormalTransform() * vaNormal);
	#ifdef MC_NORMAL_MAP
		tbnMatrix[0] = normalize(srGetNormalTransform() * at_tangent.xyz);
		tbnMatrix[1] = cross(tbnMatrix[0], tbnMatrix[2]) * sign(at_tangent.w);
	#endif

	#ifdef TAA_ENABLED
		gl_Position.xy += taaOffset * gl_Position.w;
	#endif

	lightmap = clamp(vec4(vaUV2, 0.0, 1.0).xy * (1.0 / 240.0), 0.0, 1.0);
}