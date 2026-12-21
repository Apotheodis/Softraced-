#version 450 core

#define IS_END
#define SR_ATROUS_WRITE_SCRATCH
#define SR_ATROUS_PASS 2
#define SR_ATROUS_RADIUS 2
#include "/program/Softraced_atrous.comp"
