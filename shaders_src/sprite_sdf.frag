#version 450

layout(set = 0, binding = 0) uniform sampler2D tex;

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

layout(location = 0) in vec2 vUv;
layout(location = 1) in vec4 vTint;
layout(location = 2) in vec4 vParams;
layout(location = 3) in vec4 vExtra;
layout(location = 4) in vec2 vScreen;
layout(location = 0) out vec4 outColor;

vec4 toLinear(vec4 c) { return vec4(pow(max(c.rgb, vec3(0.0)), vec3(2.2)), c.a); }

void main() {
    float sd = texture(tex, vUv).r;
    float spread = fwidth(sd) * 1.5 + 0.01;
    float alpha = smoothstep(0.5 - spread, 0.5 + spread, sd);
    if (vExtra.x > 0.0) {
        float o = clamp(vExtra.x, 0.01, 0.49);
        float ring = smoothstep(0.5 - o - spread, 0.5 - o + spread, sd);
        alpha = max(alpha, ring * (1.0 - alpha));
    }
    vec4 tint = toLinear(vTint);
    outColor = vec4(tint.rgb, alpha * tint.a);
}
