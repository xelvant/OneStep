#version 450

layout(set = 0, binding = 0) uniform sampler2D tex;

layout(push_constant) uniform Push {
    vec2 viewport;
    int  mode;
    float spread;
    float pad0;
    float pad1;
} push;

layout(location = 0) in vec2 vUv;
layout(location = 1) in vec4 vColor;
layout(location = 0) out vec4 outColor;

void main() {
    vec4 sampled = texture(tex, vUv);
    float alpha = sampled.a;
    if (push.mode == 1) {
        // SDF atlas: 0.5 is the glyph edge; spread widens the antialiasing band.
        float s = clamp(push.spread, 0.01, 0.5);
        alpha = smoothstep(0.5 - s, 0.5 + s, sampled.r);
        sampled.rgb = vec3(1.0);
    }
    outColor = vec4(sampled.rgb * vColor.rgb, alpha * vColor.a);
}
