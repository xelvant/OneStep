#version 450

layout(location = 0) in vec2 inPos;
layout(location = 1) in vec2 inUv;
layout(location = 2) in vec4 inColor;   // packed sRGB RGBA8, decoded by the format
layout(location = 3) in vec4 inParams;  // shader-specific parameters
layout(location = 4) in vec4 inGeom;    // analytic shape geometry / arc angles
layout(location = 5) in vec4 inClip;    // x0,y0,x1,y1 scissor/SDF clip in framebuffer pixels
layout(location = 6) in vec4 inClipParams; // x=round radius, y=enabled, z=depth, w=clip w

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

layout(location = 0) out vec2 vUv;
layout(location = 1) out vec4 vColor;
layout(location = 2) out vec4 vParams;
layout(location = 3) out vec4 vGeom;
layout(location = 4) out vec4 vClip;
layout(location = 5) out vec4 vClipParams;
layout(location = 6) out vec2 vScreen;

void main() {
    vUv = inUv;
    vColor = inColor;
    vParams = inParams;
    vGeom = inGeom;
    vClip = inClip;
    vClipParams = inClipParams;
    vScreen = inPos;
    // Vulkan NDC y=-1 is the top edge with a positive-height viewport. The old
    // 1-y mapping inverted every canvas quad, putting HUD/text at the bottom
    // and mirroring it vertically.
    vec2 ndc = vec2(inPos.x / max(pc.viewport.x, 1.0) * 2.0 - 1.0,
                    inPos.y / max(pc.viewport.y, 1.0) * 2.0 - 1.0);
    // Vulkan NDC z is [0,1]; the old *2-1 mapping produced z=-1 for depth 0,
    // which clipped every screen-space canvas quad. World-space face quads carry
    // their real clip w here so rasterizer interpolation of UVs is perspective
    // correct; ordinary 2D canvas quads keep w=1 and are unchanged.
    float w = max(inClipParams.w, 1e-6f);
    gl_Position = vec4(ndc * w, clamp(inClipParams.z, 0.0, 1.0) * w, w);
}
