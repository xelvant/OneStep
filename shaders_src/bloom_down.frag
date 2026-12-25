// bloom_down.frag

#version 450
layout(location = 0) in vec2 vUV;
layout(set = 0, binding = 0) uniform sampler2D srcTex;
layout(push_constant) uniform PC { vec2 srcTexelSize; } pc;
layout(location = 0) out vec4 outColor;
void main() {
    vec2 ts = pc.srcTexelSize;
    vec3 c = vec3(0.0);
    c += texture(srcTex, vUV + vec2(-ts.x, -ts.y)).rgb;
    c += texture(srcTex, vUV + vec2( ts.x, -ts.y)).rgb;
    c += texture(srcTex, vUV + vec2(-ts.x,  ts.y)).rgb;
    c += texture(srcTex, vUV + vec2( ts.x,  ts.y)).rgb;
    outColor = vec4(c * 0.25, 1.0);
}