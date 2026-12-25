// Fullscreen triangle for the temporal resolve pass.
#version 450
layout(location = 0) out vec2 vUV;

void main() {
    vec2 pos[3] = vec2[](vec2(-1, -1), vec2(3, -1), vec2(-1, 3));
    vec2 uv[3] = vec2[](vec2(0, 0), vec2(2, 0), vec2(0, 2));
    gl_Position = vec4(pos[gl_VertexIndex], 0.0, 1.0);
    vUV = uv[gl_VertexIndex];
}
