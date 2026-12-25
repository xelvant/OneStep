#version 450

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

layout(location = 0) in vec2 vUv;
layout(location = 1) in vec4 vColor;
layout(location = 2) in vec4 vParams;
layout(location = 3) in vec4 vGeom;
layout(location = 4) in vec4 vClip;
layout(location = 5) in vec4 vClipParams;
layout(location = 6) in vec2 vScreen;
layout(location = 0) out vec4 outColor;

// vParams: x=shape, y=pie extent, z=stroke width, w=corner radius / feather
// vGeom:   xy=quad size, z=inner radius, w=arc start
float sdRoundBox(vec2 p, vec2 b, float r) {
    vec2 q = abs(p) - b + r;
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
}
float sdEllipse(vec2 p, vec2 r) {
    vec2 rr = max(r, vec2(0.0001));
    float k0 = length(p / rr);
    float k1 = length(p / (rr * rr));
    return k0 * (k0 - 1.0) / max(k1, 0.0001);
}
float clipCoverage() {
    if (vClipParams.y <= 0.5) return 1.0;
    if (vClip.z <= vClip.x || vClip.w <= vClip.y) return 0.0;
    if (vClipParams.x <= 0.0) {
        vec2 lo = step(vClip.xy, vScreen);
        vec2 hi = step(vScreen, vClip.zw);
        return lo.x * lo.y * hi.x * hi.y;
    }
    vec2 c = (vClip.xy + vClip.zw) * 0.5;
    vec2 h = (vClip.zw - vClip.xy) * 0.5;
    return 1.0 - smoothstep(-0.5, 0.5, sdRoundBox(vScreen - c, h, vClipParams.x));
}
vec4 toLinear(vec4 c) { return vec4(pow(max(c.rgb, vec3(0.0)), vec3(2.2)), c.a); }

void main() {
    float cov = clipCoverage();
    if (cov <= 0.0) discard;
    vec2 halfSize = vGeom.xy * 0.5;
    vec2 p = (vUv - 0.5) * vGeom.xy;
    float shape = vParams.x;
    float stroke = max(vParams.z, 0.75);
    float aa = stroke;
    float d = 1e6;

    if (shape < 0.5) {                 // line / capsule
        d = stroke * 0.5 - abs(vUv.y - 0.5) * vGeom.y;
    } else if (shape < 1.5) {          // round rect outline
        d = abs(sdRoundBox(p, halfSize, min(vParams.w, min(halfSize.x, halfSize.y)))) - stroke * 0.5;
    } else if (shape < 2.5) {          // ellipse outline
        d = abs(sdEllipse(p, halfSize)) - stroke * 0.5;
    } else if (shape < 3.5) {          // circle outline
        d = abs(length(p) - halfSize.x) - stroke * 0.5;
    } else if (shape < 4.5) {          // arc
        d = abs(sdEllipse(p, halfSize)) - stroke * 0.5;
        float rel = mod(atan(p.y, p.x) - vGeom.w + 6.2831853, 6.2831853);
        if (rel > vGeom.z) d = 1e6;
    } else if (shape < 5.5) {          // ring
        float inner = max(vGeom.z, 0.5);
        d = abs(length(p) - halfSize.x) - max(halfSize.x - inner, stroke) * 0.5;
    } else if (shape < 6.5) {          // pie
        float inner = max(vGeom.z, 0.0);
        float rel = mod(atan(p.y, p.x) - vGeom.w + 6.2831853, 6.2831853);
        if (rel > vParams.y) d = 1e6;
        else if (length(p) < inner) d = -1.0;
        else d = 1.0;
    } else if (shape < 7.5) {          // glow / soft shadow falloff
        d = 1.0 - clamp(length((vUv - 0.5) * 2.0), 0.0, 1.0);
    } else if (shape < 8.5) {          // filled ellipse/circle
        d = sdEllipse(p, halfSize);
    } else {                           // filled round rect
        d = sdRoundBox(p, halfSize, min(vParams.w, min(halfSize.x, halfSize.y)));
    }

    float alpha = 1.0 - smoothstep(-aa * 0.5, aa * 0.5, d);
    if (alpha <= 0.0) discard;
    vec4 c = toLinear(vColor);
    if (shape > 6.5 && shape < 7.5) c.a *= d * d;
    outColor = vec4(c.rgb, c.a * alpha * cov);
}
