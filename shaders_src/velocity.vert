// OneStep-adapted velocity vertex shader, ported from CryoTheatre.
// Static geometry uses the current instance matrix for both frames, so the
// resulting motion vectors are camera-motion only unless per-object history is added.
#version 450

layout(location = 0) in vec3 inPos;
layout(location = 1) in vec2 inUV;
layout(location = 2) in vec3 inNormal;
layout(location = 3) in vec3 inTangent;
layout(location = 4) in float inMaterial;

layout(location = 0) out vec4 vCurrClip;
layout(location = 1) out vec4 vPrevClip;

layout(set = 0, binding = 0) uniform VelocityCameraUBO {
    mat4 view;
    mat4 projection;
    mat4 prevView;
    mat4 prevProjection;
    vec4 screenParams; // xy = screenSize
} cam;

// OneStep instance layout: mat4 model at offset 0, material index at offset 64.
layout(std430, set = 0, binding = 1) readonly buffer Instances {
    mat4 models[];
} instances;

layout(push_constant) uniform PushConstants {
    int instanceBase;
    int pad;
} pc;

void main() {
    mat4 model = instances.models[gl_InstanceIndex + pc.instanceBase];
    vec4 worldPos = model * vec4(inPos, 1.0);

    vCurrClip = cam.projection * cam.view * worldPos;
    vPrevClip = cam.prevProjection * cam.prevView * worldPos;
    gl_Position = vCurrClip;
}
