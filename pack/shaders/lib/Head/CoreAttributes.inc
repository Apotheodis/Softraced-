#ifndef SR_CORE_ATTRIBUTES_INCLUDED
#define SR_CORE_ATTRIBUTES_INCLUDED
in vec3 vaPosition;
in vec4 vaColor;
in vec3 vaNormal;
in vec2 vaUV0;
in ivec2 vaUV2;
uniform mat4 modelViewMatrix;
uniform mat4 modelViewMatrixInverse;
uniform mat4 projectionMatrix;
uniform mat4 projectionMatrixInverse;
vec3 srTransformNormal(vec3 n) { return modelViewMatrix[0].xyz * n.x + modelViewMatrix[1].xyz * n.y + modelViewMatrix[2].xyz * n.z; }
mat3 srGetNormalTransform() { return mat3(modelViewMatrix[0].xyz, modelViewMatrix[1].xyz, modelViewMatrix[2].xyz); }
uniform mat4 textureMatrix;
uniform vec3 chunkOffset;
const mat4 TEXTURE_MATRIX_2 = mat4(
 vec4(0.00390625, 0.0, 0.0, 0.0),
 vec4(0.0, 0.00390625, 0.0, 0.0),
 vec4(0.0, 0.0, 0.00390625, 0.0),
 vec4(0.03125, 0.03125, 0.03125, 1.0)
);
#endif
