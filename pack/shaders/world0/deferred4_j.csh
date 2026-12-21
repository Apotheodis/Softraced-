#version 450 core

#define IS_OVERWORLD
#define SR_ATROUS_WRITE_SCRATCH
#define SR_ATROUS_PASS 4
#define SR_ATROUS_RADIUS 8
#include "/program/Softraced_atrous.comp"
