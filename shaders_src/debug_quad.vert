#version 450

layout(location = 0) in vec2 inPos;
layout(location = 1) in vec2 inUv;
layout(location = 2) in vec4 inColor;

layout(push_constant) uniform Push {
    vec2 viewport;
    int  mode;
    float spread;
    float pad0;
    float pad1;
} push;

layout(location = 0) out vec2 vUv;
layout(location = 1) out vec4 vColor;

void main() {
    vUv = inUv;
    vColor = inColor;
    vec2 ndc = vec2(inPos.x / max(push.viewport.x, 1.0) * 2.0 - 1.0,
                    1.0 - inPos.y / max(push.viewport.y, 1.0) * 2.0);
    gl_Position = vec4(ndc, 0.0, 1.0);
}
