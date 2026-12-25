#version 450

layout(location = 0) in vec3 inPos;
layout(location = 1) in vec3 inNormal;
layout(location = 2) in vec2 inUv;
layout(location = 3) in vec4 inColor;
layout(location = 4) in vec4 inTex; // layer, material, flags(1=nearest,2=srgb,4=remapped), face

layout(set = 0, binding = 0) uniform CameraUBO {
    mat4 view;
    mat4 proj;
    vec4 camPos;
} cam;

layout(push_constant) uniform PC {
    mat4 model;
} pc;

layout(location = 0) out vec2 vUv;
layout(location = 1) out vec4 vColor;
layout(location = 2) out vec3 vNormal;
layout(location = 3) flat out ivec4 vTex;

void main() {
    vec4 world = pc.model * vec4(inPos, 1.0);
    gl_Position = cam.proj * cam.view * world;
    vUv = inUv;
    vColor = inColor;
    vNormal = inNormal;
    vTex = ivec4(inTex + 0.5);
}
