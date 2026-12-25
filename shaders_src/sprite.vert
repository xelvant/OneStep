#version 450

layout(location = 0) in vec2 inCorner;   // 0..1
layout(location = 1) in mat4 inModel;    // locations 1-4
layout(location = 5) in vec4 inTint;
layout(location = 6) in vec4 inUv;
layout(location = 7) in vec4 inParams;   // x=mode y=fixedAxisFlag z=cutout w=pixelSnap
layout(location = 8) in vec4 inExtra;    // x=outline y=dissolve z=hitFlash w=unused

layout(push_constant) uniform PC {
    mat4 viewProj;
    vec3 cameraRight;
    float pad0;
    vec3 cameraUp;
    float pad1;
    vec3 cameraPos;
    float time;
    vec2 viewport;
    float pad2;
    float pad3;
} pc;

layout(location = 0) out vec2 vUv;
layout(location = 1) out vec4 vTint;
layout(location = 2) out vec4 vParams;
layout(location = 3) out vec4 vExtra;
layout(location = 4) out vec2 vScreen;

void main() {
    vec3 right = normalize(pc.cameraRight);
    vec3 up = normalize(pc.cameraUp);
    int mode = int(inParams.x + 0.5);
    if (mode == 1) up = vec3(0.0, 1.0, 0.0);
    else if (mode == 2) { right = vec3(1.0, 0.0, 0.0); up = vec3(0.0, 1.0, 0.0); }
    else if (mode == 3) { right = vec3(1.0, 0.0, 0.0); up = vec3(0.0, 0.0, 1.0); }
    else if (mode == 4 && inParams.y > 0.5) {
        vec3 axis = normalize(vec3(right.x, right.y, right.z));
        right = normalize(cross(axis, up));
        up = axis;
    } else if (mode == 0) {
        // FULL: use camera right/up supplied in the camera UBO.
    } else {
        right = vec3(1.0, 0.0, 0.0); up = vec3(0.0, 1.0, 0.0);
    }

    vec2 centered = inCorner - vec2(0.5);
    vec3 world = vec3(inModel[3]);
    world += right * (centered.x * inModel[0][0]) + up * (centered.y * inModel[1][1]);

    vec4 clip = pc.viewProj * vec4(world, 1.0);
    if (inParams.w > 0.5 && clip.w > 0.0) {
        vec2 px = clip.xy / clip.w * pc.viewport * 0.5;
        px = floor(px) + 0.5;
        clip.xy = px / (pc.viewport * 0.5) * clip.w;
    }
    gl_Position = clip;
    vUv = mix(inUv.xy, inUv.zw, inCorner);
    if (inExtra.z > 0.0) {
        vUv.y = 1.0 - vUv.y;
    }
    vTint = inTint;
    vParams = inParams;
    vExtra = inExtra;
    vScreen = gl_Position.xy / max(gl_Position.w, 0.0001);
}
