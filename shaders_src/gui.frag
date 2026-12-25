#version 450

layout(location = 0) in vec2 vUV;
layout(location = 1) in vec4 vColor;

layout(set = 0, binding = 0) uniform sampler2D fontAtlas;

layout(location = 0) out vec4 outColor;

void main() {
    // Solid quads carry a negative UV sentinel; glyphs use the baked atlas rect.
    if (vUV.x < -0.5) {
        outColor = vColor;
    } else {
        float coverage = texture(fontAtlas, vUV).a;
        outColor = vec4(vColor.rgb, vColor.a * coverage);
    }
}
