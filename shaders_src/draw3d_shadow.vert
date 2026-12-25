#version 450

// Depth-only shadow pass for M3x immediate solids. Vertices are already world-space;
// only the light view-projection matrix from binding 0 is needed. The full 96-byte
// Draw3D push block is declared so the same push data can be reused as the HDR pass.
layout(set = 0, binding = 0) uniform ShadowUBO {
    mat4 lightViewProj;
} shadowUbo;

layout(push_constant) uniform Draw3DPC {
    mat4 model;     // 0..63
    vec4 material;  // 64: unused in depth-only pass
    vec4 options;   // 80: unused in depth-only pass
} pc;

layout(location = 0) in vec3 inPos;

void main() {
    gl_Position = shadowUbo.lightViewProj * pc.model * vec4(inPos, 1.0);
}
