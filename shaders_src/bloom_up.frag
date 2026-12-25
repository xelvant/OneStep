// bloom_up.frag

#version 450
layout(location = 0) in vec2 vUV;
layout(set = 0, binding = 0) uniform sampler2D srcTex;
layout(set = 0, binding = 1) uniform sampler2D accumTex;
layout(push_constant) uniform PC { vec2 srcTexelSize; float intensity; } pc;
layout(location = 0) out vec4 outColor;
void main() {
    vec2 ts = pc.srcTexelSize;
    // 9-tap tent upsample
    vec3 c = vec3(0.0);
    c += texture(srcTex, vUV + vec2(-ts.x, -ts.y)).rgb * 1.0;
    c += texture(srcTex, vUV + vec2( 0.0, -ts.y)).rgb * 2.0;
    c += texture(srcTex, vUV + vec2( ts.x, -ts.y)).rgb * 1.0;
    c += texture(srcTex, vUV + vec2(-ts.x,  0.0)).rgb * 2.0;
    c += texture(srcTex, vUV).rgb * 4.0;
    c += texture(srcTex, vUV + vec2( ts.x,  0.0)).rgb * 2.0;
    c += texture(srcTex, vUV + vec2(-ts.x,  ts.y)).rgb * 1.0;
    c += texture(srcTex, vUV + vec2( 0.0,  ts.y)).rgb * 2.0;
    c += texture(srcTex, vUV + vec2( ts.x,  ts.y)).rgb * 1.0;
    c /= 16.0;
    vec3 accum = texture(accumTex, vUV).rgb;
    outColor = vec4(c + accum, 1.0);
}