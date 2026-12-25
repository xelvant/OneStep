#version 450

layout(set = 0, binding = 0) uniform CameraUBO {
    mat4 view;
    mat4 proj;
    vec4 camPos;
    int tilesPerRow;
    int atlasSize;
    mat4 lightViewProj;
    vec4 shadowParams;
    mat4 invViewProj;
} cam;

layout(push_constant) uniform LinePC {
    mat4 model;
    vec4 tint;
} pc;

layout(location = 0) in vec3 inPos;
layout(location = 1) in vec4 inColor;

layout(location = 0) out vec4 vColor;

void main() {
    vColor = inColor * pc.tint;
    gl_Position = cam.proj * cam.view * pc.model * vec4(inPos, 1.0);
}
