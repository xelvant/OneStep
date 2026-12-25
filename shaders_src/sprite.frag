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
    vec2 uv = vUv;
    if (vExtra.y > 0.0) {
        float n = fract(sin(dot(floor(vScreen * 64.0), vec2(12.9898, 78.233))) * 43758.5453);
        if (n < vExtra.y) discard;
    }
    float outline = vExtra.x;
    vec4 s;
    if (outline > 0.0) {
        vec2 px = 1.0 / max(pc.viewport, vec2(1.0)) * outline;
        float a = texture(tex, uv).a;
        a = max(a, texture(tex, uv + vec2(px.x, 0.0)).a);
        a = max(a, texture(tex, uv - vec2(px.x, 0.0)).a);
        a = max(a, texture(tex, uv + vec2(0.0, px.y)).a);
        a = max(a, texture(tex, uv - vec2(0.0, px.y)).a);
        s = vec4(texture(tex, uv).rgb, a);
    } else {
        s = texture(tex, uv);
    }
    float cutout = vParams.z;
    if (cutout > 0.0 && s.a < cutout) discard;
    vec4 tint = toLinear(vTint);
    vec3 rgb = s.rgb * tint.rgb;
    rgb = mix(rgb, vec3(1.0, 0.2, 0.2), clamp(vExtra.z, 0.0, 1.0));
    outColor = vec4(rgb, s.a * tint.a);
}
