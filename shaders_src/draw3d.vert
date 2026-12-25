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

// Shared by draw3d.frag. 96 bytes, well inside the engine's 128-byte push range.
layout(push_constant) uniform Draw3DPC {
    mat4 model;     // 0..63
    vec4 material;  // 64: roughness, metallic, ao, emissive
    vec4 options;   // 80: flags.x, layer, reserved, reserved
} pc;

layout(location = 0) in vec3 inPos;
layout(location = 1) in vec3 inNormal;
layout(location = 2) in vec2 inUV;
layout(location = 3) in vec4 inColor;

layout(location = 0) out vec3 vWorldPos;
layout(location = 1) out vec3 vNormal;
layout(location = 2) out vec2 vUV;
layout(location = 3) out vec4 vColor;

void main() {
    vec4 world = pc.model * vec4(inPos, 1.0);
    vWorldPos = world.xyz;
    // Primitive instances use uniform scale in M3x; the normal matrix is therefore
    // the upper-left 3x3 of the model matrix.
    vNormal = normalize(mat3(pc.model) * inNormal);
    vUV = inUV;
    vColor = inColor;
    gl_Position = cam.proj * cam.view * world;
}
