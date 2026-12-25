#version 450

// Depth-only pass. Only position and the instance model matrix are needed;
// the remaining PBR vertex attributes are supplied but intentionally unused.
layout(location = 0) in vec3 inPos;

layout(set = 0, binding = 0) uniform ShadowUBO {
    mat4 lightViewProj;
} shadowUbo;

struct Instance {
    mat4 model;
    int materialIndex;
    int pad0;
    int pad1;
    int pad2;
};

layout(set = 0, binding = 1) readonly buffer InstanceBuffer {
    Instance instances[];
};

layout(push_constant) uniform PC {
    int instanceBase;
} pc;

void main() {
    Instance inst = instances[gl_InstanceIndex + pc.instanceBase];
    gl_Position = shadowUbo.lightViewProj * inst.model * vec4(inPos, 1.0);
}
