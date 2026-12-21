#version 450 core

#define IS_OVERWORLD
#define SR_ATROUS_READ_SCRATCH
#define SR_ATROUS_PASS 5
#define SR_ATROUS_RADIUS 16
#include "/program/Softraced_atrous.comp"
