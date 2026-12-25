#version 450

layout(set = 0, binding = 0) uniform sampler2D tex;

layout(push_constant) uniform PC {
    vec2 viewport;
    float time;
    float pad0;
    vec4 pad1;
    float pad2;
    float pad3;
    float pad4;
    float pad5;
} pc;

layout(location = 0) in vec2 vUv;
layout(location = 1) in vec4 vColor;
layout(location = 2) in vec4 vParams;
layout(location = 3) in vec4 vGeom;
layout(location = 4) in vec4 vClip;
layout(location = 5) in vec4 vClipParams;
layout(location = 6) in vec2 vScreen;
layout(location = 0) out vec4 outColor;

float sdRoundBox(vec2 p, vec2 b, float r) {
    vec2 q = abs(p) - b + r;
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
}
float clipCoverage() {
    if (vClipParams.y <= 0.5) return 1.0;
    if (vClip.z <= vClip.x || vClip.w <= vClip.y) return 0.0;
    if (vClipParams.x <= 0.0) {
        vec2 lo = step(vClip.xy, vScreen);
        vec2 hi = step(vScreen, vClip.zw);
        return lo.x * lo.y * hi.x * hi.y;
    }
    vec2 c = (vClip.xy + vClip.zw) * 0.5;
    vec2 h = (vClip.zw - vClip.xy) * 0.5;
    return 1.0 - smoothstep(-0.5, 0.5, sdRoundBox(vScreen - c, h, vClipParams.x));
}
vec4 toLinear(vec4 c) { return vec4(pow(max(c.rgb, vec3(0.0)), vec3(2.2)), c.a); }

void main() {
    float cov = clipCoverage();
    if (cov <= 0.0) discard;
    float s = texture(tex, vUv).r;
    float spread = clamp(vParams.x, 0.01, 0.5);
    float center = 0.5;
    float alpha = smoothstep(center - spread, center + spread, s);
    if (vParams.y > 0.0) {
        float o = clamp(vParams.y, 0.01, 0.49);
        float outer = smoothstep(center - o - spread, center - o + spread, s);
        alpha = max(alpha, outer * (1.0 - alpha));
    }
    vec4 c = toLinear(vColor);
    outColor = vec4(c.rgb, c.a * alpha * cov);
}
