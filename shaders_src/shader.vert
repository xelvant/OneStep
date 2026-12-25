#version 450

layout(location = 0) in vec3 inPos;
layout(location = 1) in vec2 inUV;
layout(location = 2) in vec3 inNormal;
layout(location = 3) in vec3 inTangent;
layout(location = 4) in float inMaterial; // per-part material slot; -1 => use instance material

layout(set = 0, binding = 0) uniform CameraUBO {
    mat4 view;            // 0
    mat4 proj;            // 64
    vec4 camPos;          // 128
    int tilesPerRow;      // 144
    int atlasSize;        // 148
    mat4 lightViewProj;   // 160
    vec4 shadowParams;    // 224: x bias, y enabled, z extent, w unused
    mat4 invViewProj;     // 240
    vec4 renderFlags;     // 304: x = PBR enabled, y/z/w reserved
} cam;

struct Instance {
    mat4 model;
    int materialIndex;
    int _pad0;
    int _pad1;
    int _pad2;
};

layout(set = 0, binding = 1) readonly buffer InstanceBuffer {
    Instance instances[];
};

layout(push_constant) uniform PC {
    int instanceBase;
    int forceAlpha; // billboard draws composite texture alpha even for MASK/OPAQUE materials
} pc;

layout(location = 0) out vec3 vWorldPos;
layout(location = 1) out vec2 vUV;
layout(location = 2) out vec3 vNormal;
layout(location = 3) out vec3 vTangent;
layout(location = 4) flat out int vMaterialIndex;

void main() {
    Instance inst = instances[gl_InstanceIndex + pc.instanceBase];
    vec4 worldPos = inst.model * vec4(inPos, 1.0);
    gl_Position = cam.proj * cam.view * worldPos;

    vWorldPos = worldPos.xyz;
    vUV = inUV;
    // Normals need the inverse transpose for non-uniform entity scale; tangents
    // are directions and use the model matrix directly.
    vNormal = transpose(inverse(mat3(inst.model))) * inNormal;
    vTangent = mat3(inst.model) * inTangent;
    int localMaterial = int(inMaterial + 0.5);
    vMaterialIndex = localMaterial >= 0 ? localMaterial : inst.materialIndex;
}