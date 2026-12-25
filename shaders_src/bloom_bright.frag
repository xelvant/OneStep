// bloom_bright.frag

#version 450
layout(location = 0) in vec2 vUV;
layout(set = 0, binding = 0) uniform sampler2D hdrTex;
layout(push_constant) uniform PC { float threshold; float knee; } pc;
layout(location = 0) out vec4 outColor;
void main() {
    vec3 c = texture(hdrTex, vUV).rgb;
    float luma = dot(c, vec3(0.2126, 0.7152, 0.0722));
    float knee = pc.knee;
    float soft = luma - pc.threshold + knee;
    soft = clamp(soft, 0.0, 2.0 * knee);
    soft = soft * soft / (4.0 * knee + 0.0001);
    float weight = max(soft, luma - pc.threshold) / max(luma, 0.0001);
    outColor = vec4(c * weight, 1.0);
}