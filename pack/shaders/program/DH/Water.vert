#include "/lib/Head/CoreAttributes.inc"

uniform vec3 cameraPosition;
uniform mat4 gbufferModelViewInverse;
uniform vec2 taaOffset;

#if defined VOXY
	uniform mat4 vxProj;
	#define dhProjection vxProj
#else
	uniform mat4 dhProjection;
#endif

uniform mat4 gbufferModelView;

out vec4 tint;
// out vec2 texcoord;
out vec3 minecraftPos;
out vec4 viewPos;

out vec2 lightmap;

flat out mat3 tbnMatrix;

flat out uint materialIDs;

#include "/lib/Head/Common.inc"

void main() {
	tint = vaColor;
	// texcoord = mat2(textureMatrix) * vec4(vaUV0, 0.0, 1.0).xy + textureMatrix[3].xy;

	viewPos = modelViewMatrix * vec4(vaPosition + chunkOffset, 1.0);
	gl_Position = dhProjection * viewPos;

	#ifdef TAA_ENABLED
		gl_Position.xy += taaOffset * gl_Position.w;
	#endif

	minecraftPos = transMAD(gbufferModelViewInverse, viewPos.xyz) + cameraPosition;

    tbnMatrix[2] = normalize(srGetNormalTransform() * vaNormal);
    tbnMatrix[0] = normalize(gbufferModelView[0].xyz);
    tbnMatrix[1] = normalize(gbufferModelView[2].xyz);

	vec2 rawLightmap = max(vec4(vaUV2, 0.0, 1.0).xy, vec4(vaUV2, 0.0, 1.0).xy);
	lightmap = clamp(max(rawLightmap.x, rawLightmap.y) > 1.0 ? rawLightmap * (1.0 / 240.0) : rawLightmap, 0.0, 1.0);

	materialIDs = dhMaterialId == DH_BLOCK_WATER ? 17u : 16u;
}
