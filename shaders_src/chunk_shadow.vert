#version 450

// Depth-only chunk shadow pass. Chunk vertices use the 64-byte CHUNK layout;
// only world position is consumed here. The light matrix comes from the legacy
// shadow descriptor set (binding 0), never from the HDR camera UBO.
layout(location = 0) in vec3 inPos;

layout(set = 0, binding = 0) uniform ShadowUBO {
    mat4 lightViewProj;
} shadowUbo;

layout(push_constant) uniform PC {
    mat4 model;
} pc;

void main() {
    gl_Position = shadowUbo.lightViewProj * pc.model * vec4(inPos, 1.0);
}
