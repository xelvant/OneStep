#version 450

layout(location = 0) in vec3 inPos;
layout(location = 1) in vec2 inUV;
layout(location = 2) in vec3 inNormal;
layout(location = 3) in vec3 inTangent;
layout(location = 4) in float inMaterial; // per-part material slot; -1 => use instance material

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
    int forceAlpha;
} pc;

layout(location = 0) out vec3 vWorldPos;
layout(location = 1) out vec2 vUV;
layout(location = 2) out vec3 vNormal;
layout(location = 3) out vec3 vTangent;
layout(location = 4) flat out int vMaterialIndex;

void main() {
    Instance inst = instances[gl_InstanceIndex + pc.instanceBase];

    // The instance matrix supplies world centre and scale only; orientation is
    // replaced by the camera basis so XY-plane sprites always face the viewer.
    vec3 centre = inst.model[3].xyz;
    vec3 scale = vec3(length(inst.model[0].xyz),
                      length(inst.model[1].xyz),
                      length(inst.model[2].xyz));

    // Rows of the view matrix are the camera's world-space right/up/back vectors.
    vec3 right = normalize(vec3(cam.view[0][0], cam.view[1][0], cam.view[2][0]));
    vec3 up = normalize(vec3(cam.view[0][1], cam.view[1][1], cam.view[2][1]));
    vec3 toCamera = normalize(vec3(cam.view[0][2], cam.view[1][2], cam.view[2][2]));

    vec3 world = centre
               + right * (inPos.x * scale.x)
               + up * (inPos.y * scale.y)
               + toCamera * (inPos.z * scale.z);

    gl_Position = cam.proj * cam.view * vec4(world, 1.0);

    vWorldPos = world;
    vUV = inUV;
    // Face-on normal/tangent keep PBR lighting stable as the camera turns.
    vNormal = toCamera;
    vTangent = right;
    int localMaterial = int(inMaterial + 0.5);
    vMaterialIndex = localMaterial >= 0 ? localMaterial : inst.materialIndex;
}
