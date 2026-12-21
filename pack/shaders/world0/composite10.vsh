#version 450 core
#include "/lib/Head/CoreAttributes.inc"

//out vec2 screenCoord;

void main() {
	gl_Position = vec4(vec4(vaPosition + chunkOffset, 1.0).xy * 2.0 - 1.0, 0.0, 1.0);

	//screenCoord = vec4(vaUV0, 0.0, 1.0).xy;
}
