#version 450 core
#include "/lib/Head/CoreAttributes.inc"

void main() {
	gl_Position = vec4(vec4(vaPosition + chunkOffset, 1.0).xy * vec2(1.0, 2.0) - 1.0, 0.0, 1.0);
}
