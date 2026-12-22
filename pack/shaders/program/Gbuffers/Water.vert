#include "/lib/Head/CoreAttributes.inc"

uniform vec3 cameraPosition;
uniform mat4 gbufferModelViewInverse;
uniform vec2 taaOffset;
uniform int frameCounter;

#ifndef MC_GL_VENDOR_INTEL
	#define attribute in
#endif

attribute vec4 mc_Entity;
attribute vec4 at_tangent;

out vec4 tint;
out vec2 texcoord;
out vec3 minecraftPos;
out vec4 viewPos;

out vec2 lightmap;

flat out mat3 tbnMatrix;

flat out uint materialIDs;

#include "/Settings.glsl"

#ifdef WATER_PHYSICS
	#include "/lib/Water/WaterSim.glsl"
#endif




void main() {
	tint = vaColor;
	texcoord = mat2(textureMatrix) * vec4(vaUV0, 0.0, 1.0).xy + textureMatrix[3].xy;

	
		viewPos = modelViewMatrix * vec4(vaPosition + chunkOffset, 1.0);

	#ifdef WATER_PHYSICS
		if (int(mc_Entity.x) == 10017 && abs(vaNormal.y) > 0.5) {
			vec3 worldPosition = mat3(gbufferModelViewInverse) * viewPos.xyz + gbufferModelViewInverse[3].xyz + cameraPosition;
			float surfaceOffset = clamp(WaterStateSample(worldPosition.xz, cameraPosition.xz, frameCounter) * WATER_DISPLACEMENT, -0.25, 0.25);
			viewPos.xyz += vec3(gbufferModelViewInverse[0].y, gbufferModelViewInverse[1].y, gbufferModelViewInverse[2].y) * surfaceOffset;
		}
	#endif

	gl_Position = projectionMatrix * viewPos;

	minecraftPos = mat3(gbufferModelViewInverse) * viewPos.xyz + gbufferModelViewInverse[3].xyz + cameraPosition;

    tbnMatrix[2] = normalize(srGetNormalTransform() * vaNormal);
    tbnMatrix[0] = normalize(srGetNormalTransform() * at_tangent.xyz);
    tbnMatrix[1] = cross(tbnMatrix[0], tbnMatrix[2]) * sign(at_tangent.w);

	#ifdef TAA_ENABLED
		gl_Position.xy += taaOffset * gl_Position.w;
	#endif

	lightmap = clamp(vec4(vaUV2, 0.0, 1.0).xy * (1.0 / 240.0), 0.0, 1.0);

	materialIDs = max(uint(mc_Entity.x - 1e4), 16u);
}