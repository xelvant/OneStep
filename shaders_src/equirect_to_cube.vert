#version 450

layout(location = 0) out vec3 outDir;

layout(push_constant) uniform FaceIndex {
    int face;
} pc;

layout(set = 0, binding = 0) uniform ViewMatrices {
    mat4 invViews[6];
} views;

void main() {
    vec2 positions[3] = vec2[](
        vec2(-1.0, -1.0), vec2(3.0, -1.0), vec2(-1.0, 3.0)
    );
    vec2 p = positions[gl_VertexIndex];
    gl_Position = vec4(p, 0.0, 1.0);

    vec4 dir4 = views.invViews[pc.face] * vec4(p.x, p.y, -1.0, 0.0);
    outDir = dir4.xyz;
}
