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
    vec4 s = texture(tex, vUv);
    if (vParams.z > 0.0 && s.a < vParams.z) discard;
    vec4 tint = toLinear(vColor);
    // vParams.x > 0 selects a ramp texture; the ramp is sampled with UV.x and its
    // intensity is modulated by vertex alpha (keeps gradients in one draw).
    if (vParams.x > 0.5) {
        vec4 ramp = texture(tex, vec2(vUv.x, 0.5));
        outColor = vec4(ramp.rgb, ramp.a * tint.a * cov);
        return;
    }
    outColor = vec4(s.rgb * tint.rgb, s.a * tint.a * cov);
}
