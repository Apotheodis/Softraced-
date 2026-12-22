#include "/lib/Head/CoreAttributes.inc"

uniform vec2 taaOffset;
uniform int blockEntityId;
uniform vec3 cameraPosition;
uniform mat4 gbufferModelViewInverse;

//#if MC_VERSION < 11500
//	layout(location = 12) in vec4 at_tangent;
//#else
//	layout(location = 13) in vec4 at_tangent;
//#endif

out vec4 tint;
out vec2 texcoord;
out vec3 minecraftPos;
out vec4 viewPos;

out vec2 lightmap;

//flat out mat3 tbnMatrix;

flat out int materialIDs;

#include "/Settings.glsl"

void main() {
	texcoord = vec4(vaUV0, 0.0, 1.0).xy;

	lightmap = clamp(vec4(vaUV2, 0.0, 1.0).xy * (1.0 / 240.0), 0.0, 1.0);

    //tbnMatrix[2] = normalize(srGetNormalTransform() * vaNormal);
	//#if defined MC_NORMAL_MAP || defined RAIN_SPLASH_EFFECT
	//	tbnMatrix[0] = normalize(srGetNormalTransform() * at_tangent.xyz);
	//	tbnMatrix[1] = cross(tbnMatrix[0], tbnMatrix[2]) * sign(at_tangent.w);
	//#endif

	viewPos = modelViewMatrix * vec4(vaPosition + chunkOffset, 1.0);
	minecraftPos = mat3(gbufferModelViewInverse) * viewPos.xyz + gbufferModelViewInverse[3].xyz + cameraPosition;

	gl_Position = projectionMatrix * viewPos;

	#ifdef TAA_ENABLED
		gl_Position.xy += taaOffset * gl_Position.w;
	#endif

	tint = vaColor;

	materialIDs = max(blockEntityId - 10000, 0);
}