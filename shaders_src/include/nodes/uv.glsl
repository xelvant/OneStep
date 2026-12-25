#ifndef ONESTEP_NODES_UV_GLSL
#define ONESTEP_NODES_UV_GLSL

// M5 node library: UV and coordinate transforms.
// Includes noise.glsl indirectly only through the emitter's dependency tracker
// when a caller combines these helpers with noise functions.

vec2 nodesTile(vec2 uv, float x, float y) {
    return fract(uv * vec2(max(x, 1e-4), max(y, 1e-4)));
}

vec2 nodesUvOffset(vec2 uv, vec2 v) {
    return uv + v;
}

vec2 nodesRotateUv(vec2 uv, float angleRadians) {
    float c = cos(angleRadians), s = sin(angleRadians);
    return vec2(c * uv.x - s * uv.y, s * uv.x + c * uv.y);
}

vec2 nodesScaleUv(vec2 uv, float s) {
    return uv * max(s, 1e-5);
}

vec2 nodesPolar(vec2 uv) {
    vec2 p = uv * 2.0 - 1.0;
    float r = length(p);
    float a = atan(p.y, p.x);
    return vec2(r, a / 6.28318530718 + 0.5);
}

vec2 nodesSpherical(vec3 dir) {
    vec3 d = normalize(dir + vec3(1e-6));
    float u = atan(d.z, d.x) / 6.28318530718 + 0.5;
    float v = acos(clamp(d.y, -1.0, 1.0)) / 3.14159265359;
    return vec2(u, v);
}

vec2 nodesFlipbook(vec2 uv, int cols, int rows, int frame) {
    int c = max(cols, 1), r = max(rows, 1);
    int f = clamp(frame, 0, c * r - 1);
    vec2 cell = vec2(1.0 / float(c), 1.0 / float(r));
    vec2 index = vec2(float(f % c), float(f / c));
    return (index + fract(uv)) * cell;
}

// Parallax / POM: heightMap is a normalised 0..1 height texture, viewDir a
// world- or tangent-space view vector (z is the surface normal axis).
vec2 nodesParallax(vec2 uv, sampler2D heightMap, vec3 viewDir, float scale) {
    float h = texture(heightMap, uv).r;
    vec2 v = viewDir.xy / max(abs(viewDir.z), 0.1);
    return clamp(uv - v * (h - 0.5) * max(scale, 0.0), vec2(0.0), vec2(1.0));
}

vec2 nodesParallaxOcclusion(vec2 uv, sampler2D heightMap, vec3 viewDir, float scale, int steps) {
    int n = clamp(steps, 2, 32);
    vec2 dir = viewDir.xy / max(abs(viewDir.z), 0.1) * (max(scale, 0.0) / float(n));
    float layer = 1.0 / float(n);
    float depth = 0.0;
    float previousDepth = 0.0;
    vec2 p = uv;
    float h = texture(heightMap, p).r;
    for (int i = 0; i < 32; ++i) {
        if (i >= n || depth >= h) break;
        previousDepth = depth;
        p -= dir;
        depth += layer;
        h = texture(heightMap, p).r;
    }
    float after = depth - h;
    float before = after - layer;
    float weight = clamp(before / max(before - after, 1e-5), 0.0, 1.0);
    return clamp(p + dir * weight, vec2(0.0), vec2(1.0));
}

vec2 nodesFlow(vec2 uv, sampler2D flowmap, float t) {
    vec2 f = texture(flowmap, uv).xy * 2.0 - 1.0;
    float phase = fract(t * 0.25) * 2.0 - 1.0;
    return uv + f * phase * 0.25;
}

vec2 nodesDistort(vec2 uv, vec2 noise, float strength) {
    return uv + noise * strength;
}

vec2 nodesDistort(vec2 uv, float noise, float strength) {
    return uv + vec2(noise, noise * 0.73) * strength;
}

// Dominant-axis planar projection; returns the 2D coordinate only.
vec2 nodesTriplanarUv(vec3 pos, vec3 normal) {
    vec3 a = abs(normal);
    if (a.x >= a.y && a.x >= a.z) return pos.zy;
    if (a.y >= a.z) return pos.xz;
    return pos.xy;
}

vec2 nodesWorldUv(vec3 pos, int plane) {
    int p = clamp(plane, 0, 2);
    if (p == 0) return pos.xz;
    if (p == 1) return pos.xy;
    return pos.yz;
}

vec2 nodesPixelate(vec2 uv, vec2 resolution) {
    vec2 r = max(resolution, vec2(1.0));
    return (floor(uv * r) + 0.5) / r;
}

vec2 nodesPixelate(vec2 uv, float resolution) {
    float r = max(resolution, 1.0);
    return (floor(uv * r) + 0.5) / r;
}

vec2 nodesMirror(vec2 uv) {
    vec2 f = abs(fract(uv * 0.5) - 0.5) * 2.0;
    return 1.0 - f;
}

vec2 nodesKaleidoscope(vec2 uv, int segments) {
    vec2 p = uv * 2.0 - 1.0;
    float r = length(p);
    float a = atan(p.y, p.x);
    float n = float(max(segments, 2));
    float sector = 6.28318530718 / n;
    a = abs(mod(a, sector) - sector * 0.5);
    return vec2(cos(a), sin(a)) * r * 0.5 + 0.5;
}

vec2 nodesSwirl(vec2 uv, float strength) {
    vec2 p = uv - 0.5;
    float r = length(p);
    float a = strength * (1.0 - smoothstep(0.0, 0.7, r));
    float c = cos(a), s = sin(a);
    return vec2(c * p.x - s * p.y, s * p.x + c * p.y) + 0.5;
}

// Fixed-size layer interpolation helpers used by Nodes.layerBlend.
float nodesLayerWeight(float mask, float lo, float hi) {
    float t = clamp((mask - lo) / max(hi - lo, 1e-5), 0.0, 1.0);
    return t * t * (3.0 - 2.0 * t);
}

vec3 nodesLayerMix(vec3 a, vec3 b, float t) { return mix(a, b, t); }
vec4 nodesLayerMix(vec4 a, vec4 b, float t) { return mix(a, b, t); }

#endif // ONESTEP_NODES_UV_GLSL
