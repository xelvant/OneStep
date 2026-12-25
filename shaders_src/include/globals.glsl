#ifndef ONESTEP_M5_GLOBALS_GLSL
#define ONESTEP_M5_GLOBALS_GLSL

// M5 global frame state. std140/st430-friendly layout (304 bytes):
//   0 mat4 view
//  64 mat4 proj
// 128 mat4 invViewProj
// 192 vec4 cameraPos_time
// 208 vec4 resolution_deltaTime
// 224 uvec4 frame_counts
// 240 vec4 windDirection_strength
// 256 vec4 fogColor_density
// 272 vec4 sunDirection_intensity
// 288 vec3 ambientColor + float pad
layout(set = 0, binding = 18) uniform FrameUniforms {
    mat4 view;
    mat4 proj;
    mat4 invViewProj;
    vec4 cameraPos_time;
    vec4 resolution_deltaTime;
    uvec4 frame_counts;
    vec4 windDirection_strength;
    vec4 fogColor_density;
    vec4 sunDirection_intensity;
    vec3 ambientColor;
    float pad;
} frame;

// Node includes historically spell the block instance `frameUniforms`; keep that
// spelling resolvable without changing the renderer-visible block layout.
#define frameUniforms frame

float m5Time() { return frame.cameraPos_time.w; }
vec2 m5Resolution() { return frame.resolution_deltaTime.xy; }
vec3 m5WindDirection() { return frame.windDirection_strength.xyz; }
float m5WindStrength() { return frame.windDirection_strength.w; }

#endif // ONESTEP_M5_GLOBALS_GLSL
