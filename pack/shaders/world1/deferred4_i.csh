#version 450 core

#define IS_END
#define SR_ATROUS_READ_SCRATCH
#define SR_ATROUS_PASS 3
#define SR_ATROUS_RADIUS 4
#include "/program/Softraced_atrous.comp"
