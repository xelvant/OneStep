#ifndef ONESTEP_NODES_NOISE_GLSL
#define ONESTEP_NODES_NOISE_GLSL

// M5 node library: noise and procedural patterns.
// Include after #version 450 and #extension GL_GOOGLE_include_directive : require.
// All loops have compile-time constant maxima; no unbounded loops, no dynamic
// array indexing. Every function returns a bounded scalar unless noted.

// ---------------------------------------------------------------------------
// Hashes: shared building blocks. Call them directly when only a hash is needed
// so the shader emitter's dependency tracker can include this file.
// ---------------------------------------------------------------------------

float nodesHash11(float p) {
    float q = fract(p * 0.1031);
    q *= q + 33.33;
    q *= q + q;
    return fract(q);
}

float nodesHash12(vec2 p) {
    vec3 p3 = fract(vec3(p.x, p.y, p.x) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

float nodesHash13(vec3 p) {
    p = fract(p * 0.1031);
    p += dot(p, p.zyx + 31.32);
    return fract((p.x + p.y) * p.z);
}

vec2 nodesHash22(vec2 p) {
    vec3 p3 = fract(vec3(p.x, p.y, p.x) * vec3(0.1031, 0.1030, 0.0973));
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.xx + p3.yz) * p3.zy);
}

vec3 nodesHash33(vec3 p) {
    p = fract(p * vec3(0.1031, 0.1030, 0.0973));
    p += dot(p, p.yxz + 33.33);
    return fract((p.xxy + p.yxx) * p.zyx);
}

// ---------------------------------------------------------------------------
// Noise fields. Inputs are unbounded world/UV coordinates; outputs are 0..1.
// ---------------------------------------------------------------------------

float nodesValueNoise(vec2 p) {
    vec2 i = floor(p), f = fract(p);
    vec2 u = f * f * (3.0 - 2.0 * f);
    float a = nodesHash12(i);
    float b = nodesHash12(i + vec2(1.0, 0.0));
    float c = nodesHash12(i + vec2(0.0, 1.0));
    float d = nodesHash12(i + vec2(1.0, 1.0));
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

float nodesValueNoise(vec3 p) {
    vec3 i = floor(p), f = fract(p);
    vec3 u = f * f * (3.0 - 2.0 * f);
    float n000 = nodesHash13(i);
    float n100 = nodesHash13(i + vec3(1.0, 0.0, 0.0));
    float n010 = nodesHash13(i + vec3(0.0, 1.0, 0.0));
    float n110 = nodesHash13(i + vec3(1.0, 1.0, 0.0));
    float n001 = nodesHash13(i + vec3(0.0, 0.0, 1.0));
    float n101 = nodesHash13(i + vec3(1.0, 0.0, 1.0));
    float n011 = nodesHash13(i + vec3(0.0, 1.0, 1.0));
    float n111 = nodesHash13(i + vec3(1.0, 1.0, 1.0));
    return mix(mix(mix(n000, n100, u.x), mix(n010, n110, u.x), u.y),
               mix(mix(n001, n101, u.x), mix(n011, n111, u.x), u.y), u.z);
}

vec2 nodesGrad2(vec2 cell) {
    float a = nodesHash12(cell) * 6.28318530718;
    return vec2(cos(a), sin(a));
}

float nodesPerlin(vec2 p) {
    vec2 i = floor(p), f = fract(p);
    vec2 u = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
    float a = dot(nodesGrad2(i), f);
    float b = dot(nodesGrad2(i + vec2(1.0, 0.0)), f - vec2(1.0, 0.0));
    float c = dot(nodesGrad2(i + vec2(0.0, 1.0)), f - vec2(0.0, 1.0));
    float d = dot(nodesGrad2(i + vec2(1.0, 1.0)), f - vec2(1.0, 1.0));
    return clamp(mix(mix(a, b, u.x), mix(c, d, u.x), u.y) * 0.7 + 0.5, 0.0, 1.0);
}

vec3 nodesGrad3(vec3 cell) {
    return normalize(nodesHash33(cell) * 2.0 - 1.0 + vec3(1e-4));
}

float nodesPerlin(vec3 p) {
    vec3 i = floor(p), f = fract(p);
    vec3 u = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
    float a = dot(nodesGrad3(i + vec3(0.0, 0.0, 0.0)), f - vec3(0.0, 0.0, 0.0));
    float b = dot(nodesGrad3(i + vec3(1.0, 0.0, 0.0)), f - vec3(1.0, 0.0, 0.0));
    float c = dot(nodesGrad3(i + vec3(0.0, 1.0, 0.0)), f - vec3(0.0, 1.0, 0.0));
    float d = dot(nodesGrad3(i + vec3(1.0, 1.0, 0.0)), f - vec3(1.0, 1.0, 0.0));
    float e = dot(nodesGrad3(i + vec3(0.0, 0.0, 1.0)), f - vec3(0.0, 0.0, 1.0));
    float g = dot(nodesGrad3(i + vec3(1.0, 0.0, 1.0)), f - vec3(1.0, 0.0, 1.0));
    float h = dot(nodesGrad3(i + vec3(0.0, 1.0, 1.0)), f - vec3(0.0, 1.0, 1.0));
    float k = dot(nodesGrad3(i + vec3(1.0, 1.0, 1.0)), f - vec3(1.0, 1.0, 1.0));
    return clamp(mix(mix(mix(a, b, u.x), mix(c, d, u.x), u.y),
                     mix(mix(e, g, u.x), mix(h, k, u.x), u.y), u.z) * 0.7 + 0.5,
                 0.0, 1.0);
}

float nodesSimplex(vec2 v) {
    const float F2 = 0.36602540378;
    const float G2 = 0.21132486540;
    float s = (v.x + v.y) * F2;
    vec2 i = floor(v + s);
    vec2 x0 = v - i + (i.x + i.y) * G2;
    vec2 i1 = x0.x > x0.y ? vec2(1.0, 0.0) : vec2(0.0, 1.0);
    vec2 x1 = x0 - i1 + G2;
    vec2 x2 = x0 - 1.0 + 2.0 * G2;
    float a0 = nodesHash12(i) * 6.28318530718;
    float a1 = nodesHash12(i + i1) * 6.28318530718;
    float a2 = nodesHash12(i + 1.0) * 6.28318530718;
    vec3 g0 = vec3(cos(a0), sin(a0), 0.0);
    vec3 g1 = vec3(cos(a1), sin(a1), 0.0);
    vec3 g2 = vec3(cos(a2), sin(a2), 0.0);
    vec3 p0 = vec3(x0, 0.0), p1 = vec3(x1, 0.0), p2 = vec3(x2, 0.0);
    float m0 = max(0.5 - dot(p0, p0), 0.0);
    float m1 = max(0.5 - dot(p1, p1), 0.0);
    float m2 = max(0.5 - dot(p2, p2), 0.0);
    m0 *= m0; m0 *= m0; m1 *= m1; m1 *= m1; m2 *= m2; m2 *= m2;
    return clamp(70.0 * (m0 * dot(g0, p0) + m1 * dot(g1, p1) + m2 * dot(g2, p2)) * 0.5 + 0.5,
                 0.0, 1.0);
}

float nodesSimplex(vec3 v) {
    const float F3 = 0.33333333333;
    const float G3 = 0.16666666667;
    float s = (v.x + v.y + v.z) * F3;
    vec3 i = floor(v + s);
    vec3 x0 = v - i + (i.x + i.y + i.z) * G3;
    vec3 g = step(x0.yzx, x0.xyz);
    vec3 l = 1.0 - g;
    vec3 i1 = min(g.xyz, l.zxy);
    vec3 i2 = max(g.xyz, l.zxy);
    vec3 x1 = x0 - i1 + G3;
    vec3 x2 = x0 - i2 + 2.0 * G3;
    vec3 x3 = x0 - 1.0 + 3.0 * G3;
    vec4 m = max(vec4(0.6) - vec4(dot(x0, x0), dot(x1, x1), dot(x2, x2), dot(x3, x3)), 0.0);
    m *= m;
    vec4 t = m * m;
    vec3 d0 = nodesGrad3(i);
    vec3 d1 = nodesGrad3(i + i1);
    vec3 d2 = nodesGrad3(i + i2);
    vec3 d3 = nodesGrad3(i + 1.0);
    return clamp(32.0 * dot(t * t, vec4(dot(d0, x0), dot(d1, x1), dot(d2, x2), dot(d3, x3))) * 0.5 + 0.5,
                 0.0, 1.0);
}

// ---------------------------------------------------------------------------
// Voronoi / Worley. Single shared implementation, thin named accessors.
// Returns (nearest distance, cell id in 0..1, edge proximity in 0..1).
// ---------------------------------------------------------------------------

vec3 nodesVoronoiData(vec2 p) {
    vec2 ip = floor(p), fp = fract(p);
    float d1 = 8.0, d2 = 8.0, id = 0.0;
    for (int y = -1; y <= 1; ++y) {
        for (int x = -1; x <= 1; ++x) {
            vec2 g = vec2(float(x), float(y));
            vec2 o = nodesHash22(ip + g);
            vec2 r = g + o - fp;
            float d = dot(r, r);
            if (d < d1) { d2 = d1; d1 = d; id = nodesHash12(ip + g); }
            else if (d < d2) { d2 = d; }
        }
    }
    d1 = sqrt(max(d1, 0.0));
    d2 = sqrt(max(d2, 0.0));
    return vec3(clamp(d1, 0.0, 1.0), id, clamp(d2 - d1, 0.0, 1.0));
}

vec3 nodesVoronoiData(vec3 p) {
    vec3 ip = floor(p), fp = fract(p);
    float d1 = 16.0, d2 = 16.0, id = 0.0;
    for (int z = -1; z <= 1; ++z) {
        for (int y = -1; y <= 1; ++y) {
            for (int x = -1; x <= 1; ++x) {
                vec3 g = vec3(float(x), float(y), float(z));
                vec3 o = nodesHash33(ip + g);
                vec3 r = g + o - fp;
                float d = dot(r, r);
                if (d < d1) { d2 = d1; d1 = d; id = nodesHash13(ip + g); }
                else if (d < d2) { d2 = d; }
            }
        }
    }
    d1 = sqrt(max(d1, 0.0));
    d2 = sqrt(max(d2, 0.0));
    return vec3(clamp(d1, 0.0, 1.0), id, clamp(d2 - d1, 0.0, 1.0));
}

float nodesVoronoiDistance(vec2 p) { return nodesVoronoiData(p).x; }
float nodesVoronoiDistance(vec3 p) { return nodesVoronoiData(p).x; }
float nodesVoronoiCellId(vec2 p) { return nodesVoronoiData(p).y; }
float nodesVoronoiCellId(vec3 p) { return nodesVoronoiData(p).y; }
float nodesVoronoiEdge(vec2 p) { return nodesVoronoiData(p).z; }
float nodesVoronoiEdge(vec3 p) { return nodesVoronoiData(p).z; }
float nodesWorley(vec2 p) { return nodesVoronoiData(p).x; }
float nodesWorley(vec3 p) { return nodesVoronoiData(p).x; }

// ---------------------------------------------------------------------------
// Fractal summaries. octaves 1..8, gain 0..1, lacunarity > 0.
// ---------------------------------------------------------------------------

float nodesFbm(vec2 p, int octaves, float lacunarity, float gain) {
    vec2 q = p;
    float sum = 0.0, amp = 0.5, norm = 0.0;
    int n = clamp(octaves, 1, 8);
    float lac = max(lacunarity, 0.001);
    float g = clamp(gain, 0.0, 1.0);
    for (int i = 0; i < 8; ++i) {
        if (i >= n) break;
        sum += amp * nodesValueNoise(q);
        norm += amp;
        q *= lac;
        amp *= g;
    }
    return sum / max(norm, 1e-5);
}

float nodesFbm(vec3 p, int octaves, float lacunarity, float gain) {
    vec3 q = p;
    float sum = 0.0, amp = 0.5, norm = 0.0;
    int n = clamp(octaves, 1, 8);
    float lac = max(lacunarity, 0.001);
    float g = clamp(gain, 0.0, 1.0);
    for (int i = 0; i < 8; ++i) {
        if (i >= n) break;
        sum += amp * nodesValueNoise(q);
        norm += amp;
        q *= lac;
        amp *= g;
    }
    return sum / max(norm, 1e-5);
}

float nodesRidged(vec2 p, int octaves) {
    vec2 q = p;
    float sum = 0.0, amp = 0.5, norm = 0.0;
    int n = clamp(octaves, 1, 8);
    for (int i = 0; i < 8; ++i) {
        if (i >= n) break;
        float v = 1.0 - abs(nodesValueNoise(q) * 2.0 - 1.0);
        sum += amp * v * v;
        norm += amp;
        q *= 2.0;
        amp *= 0.5;
    }
    return sum / max(norm, 1e-5);
}

float nodesRidged(vec3 p, int octaves) {
    vec3 q = p;
    float sum = 0.0, amp = 0.5, norm = 0.0;
    int n = clamp(octaves, 1, 8);
    for (int i = 0; i < 8; ++i) {
        if (i >= n) break;
        float v = 1.0 - abs(nodesValueNoise(q) * 2.0 - 1.0);
        sum += amp * v * v;
        norm += amp;
        q *= 2.0;
        amp *= 0.5;
    }
    return sum / max(norm, 1e-5);
}

float nodesBillow(vec2 p, int octaves) {
    vec2 q = p;
    float sum = 0.0, amp = 0.5, norm = 0.0;
    int n = clamp(octaves, 1, 8);
    for (int i = 0; i < 8; ++i) {
        if (i >= n) break;
        sum += amp * abs(nodesValueNoise(q) * 2.0 - 1.0);
        norm += amp;
        q *= 2.03;
        amp *= 0.5;
    }
    return sum / max(norm, 1e-5);
}

float nodesBillow(vec3 p, int octaves) {
    vec3 q = p;
    float sum = 0.0, amp = 0.5, norm = 0.0;
    int n = clamp(octaves, 1, 8);
    for (int i = 0; i < 8; ++i) {
        if (i >= n) break;
        sum += amp * abs(nodesValueNoise(q) * 2.0 - 1.0);
        norm += amp;
        q *= 2.03;
        amp *= 0.5;
    }
    return sum / max(norm, 1e-5);
}

vec2 nodesCurl(vec2 p) {
    const float e = 0.01;
    float dx = nodesValueNoise(p + vec2(e, 0.0)) - nodesValueNoise(p - vec2(e, 0.0));
    float dy = nodesValueNoise(p + vec2(0.0, e)) - nodesValueNoise(p - vec2(0.0, e));
    return vec2(dy, -dx) / (2.0 * e);
}

vec3 nodesCurl(vec3 p) {
    const float e = 0.02;
    vec3 o1 = vec3(17.3, 3.1, 9.7);
    vec3 o2 = vec3(4.7, 29.1, 13.3);
    vec3 dx = vec3(e, 0.0, 0.0);
    vec3 dy = vec3(0.0, e, 0.0);
    vec3 dz = vec3(0.0, 0.0, e);

    // Curl of the vector potential F = (n(p), n(p+o1), n(p+o2)).
    float f0dy = (nodesValueNoise(p + dy) - nodesValueNoise(p - dy)) / (2.0 * e);
    float f0dz = (nodesValueNoise(p + dz) - nodesValueNoise(p - dz)) / (2.0 * e);
    float f1dx = (nodesValueNoise(p + o1 + dx) - nodesValueNoise(p + o1 - dx)) / (2.0 * e);
    float f1dz = (nodesValueNoise(p + o1 + dz) - nodesValueNoise(p + o1 - dz)) / (2.0 * e);
    float f2dx = (nodesValueNoise(p + o2 + dx) - nodesValueNoise(p + o2 - dx)) / (2.0 * e);
    float f2dy = (nodesValueNoise(p + o2 + dy) - nodesValueNoise(p + o2 - dy)) / (2.0 * e);
    return vec3(f2dy - f1dz, f0dz - f2dx, f1dx - f0dy);
}

vec2 nodesDomainWarp(vec2 p, float strength) {
    vec2 q = vec2(nodesValueNoise(p + vec2(0.0, 0.0)),
                  nodesValueNoise(p + vec2(5.2, 1.3)));
    return p + (q * 2.0 - 1.0) * strength;
}

vec3 nodesDomainWarp(vec3 p, float strength) {
    vec3 q = vec3(nodesValueNoise(p),
                  nodesValueNoise(p + vec3(5.2, 1.3, 0.7)),
                  nodesValueNoise(p + vec3(1.7, 9.2, 3.4)));
    return p + (q * 2.0 - 1.0) * strength;
}

// White / blue / generic hash noise. Inputs unbounded, output 0..1.
float nodesWhiteNoise(vec2 p) { return nodesHash12(floor(p)); }
float nodesWhiteNoise(vec3 p) { return nodesHash13(floor(p)); }
float nodesBlueNoise(vec2 screenUv) {
    return fract(52.9829189 * fract(dot(floor(screenUv), vec2(0.06711056, 0.00583715))));
}
float nodesHashValue(vec2 p) { return nodesHash12(p); }
float nodesHashValue(vec3 p) { return nodesHash13(p); }
float nodesHashValue(float p) { return nodesHash11(p); }

// ---------------------------------------------------------------------------
// Procedural patterns. UV inputs are normally 0..1 or world-scaled.
// ---------------------------------------------------------------------------

float nodesChecker(vec2 uv, float scale) {
    vec2 q = floor(uv * max(scale, 1e-3));
    return mod(q.x + q.y, 2.0);
}

float nodesStripes(vec2 uv, float count) {
    return smoothstep(0.46, 0.54, fract(uv.x * max(count, 1e-3)));
}

float nodesGrid(vec2 uv, float thickness) {
    vec2 f = fract(uv);
    vec2 g = min(f, 1.0 - f);
    return 1.0 - smoothstep(0.0, max(thickness, 1e-4), min(g.x, g.y));
}

float nodesBricks(vec2 uv, float rows, float mortar) {
    float r = max(rows, 1.0);
    float m = clamp(mortar, 0.0, 0.5);
    vec2 p = vec2(uv.x * r * 0.5, uv.y * r);
    float row = floor(p.y);
    p.x += mod(row, 2.0) * 0.5;
    vec2 f = fract(p);
    vec2 g = min(f, 1.0 - f);
    float joint = smoothstep(m, m + 0.02, min(g.x, g.y));
    return joint;
}

float nodesHexagons(vec2 uv) {
    vec2 p = uv * 2.0;
    p.y *= 0.57735026919;
    p.x -= mod(p.y, 1.0) * 0.5;
    vec2 f = abs(fract(p) - 0.5);
    float d = max(f.x * 0.8660254 + f.y * 0.5, f.y);
    return 1.0 - smoothstep(0.35, 0.5, d);
}

float nodesDots(vec2 uv) {
    vec2 f = fract(uv) - 0.5;
    float r = length(f);
    return 1.0 - smoothstep(0.18, 0.30, r);
}

float nodesGradient(vec2 uv, vec2 dir) {
    vec2 d = dir / max(length(dir), 1e-5);
    return clamp(dot(uv - 0.5, d) + 0.5, 0.0, 1.0);
}

float nodesMarble(vec2 p) {
    float n = nodesFbm(p * 2.0, 4, 2.0, 0.5);
    return 0.5 + 0.5 * sin((p.x + n * 1.5) * 8.0);
}
float nodesMarble(vec3 p) {
    float n = nodesFbm(p * 2.0, 4, 2.0, 0.5);
    return 0.5 + 0.5 * sin((p.x + n * 1.5) * 8.0);
}

float nodesWood(vec2 p) {
    float n = nodesFbm(p * 3.0, 3, 2.0, 0.5);
    float rings = fract(length(p - 0.5) * 14.0 + n * 2.0);
    return smoothstep(0.25, 0.75, rings);
}
float nodesWood(vec3 p) {
    float n = nodesFbm(p * 3.0, 3, 2.0, 0.5);
    float rings = fract(length(p.xz) * 14.0 + n * 2.0 + p.y * 0.5);
    return smoothstep(0.25, 0.75, rings);
}

float nodesClouds(vec2 p) {
    vec2 q = nodesDomainWarp(p * 2.0, 0.35);
    return smoothstep(0.35, 0.75, nodesFbm(q, 5, 2.0, 0.5));
}
float nodesClouds(vec3 p) {
    vec3 q = nodesDomainWarp(p * 2.0, 0.35);
    return smoothstep(0.35, 0.75, nodesFbm(q, 5, 2.0, 0.5));
}

float nodesLava(vec2 p) {
    float n = nodesFbm(nodesDomainWarp(p * 3.0, 0.6), 4, 2.0, 0.5);
    return smoothstep(0.45, 0.62, n);
}
float nodesLava(vec3 p) {
    float n = nodesFbm(nodesDomainWarp(p * 3.0, 0.6), 4, 2.0, 0.5);
    return smoothstep(0.45, 0.62, n);
}

float nodesCaustics(vec2 p, float t) {
    vec2 q = p * 8.0 + vec2(t * 0.3, t * 0.21);
    float a = sin(q.x + sin(q.y * 1.3 + t)) * sin(q.y + sin(q.x * 0.9 - t));
    return pow(clamp(a * 0.5 + 0.5, 0.0, 1.0), 4.0);
}
float nodesCaustics(vec3 p, float t) {
    return nodesCaustics(p.xz + p.y * 0.1, t);
}

float nodesWaves(vec2 p, float t) {
    float h = sin(p.x * 6.0 + t * 1.7) * 0.5;
    h += sin(p.y * 4.3 + t * 1.1) * 0.3;
    h += sin((p.x + p.y) * 2.7 - t * 0.8) * 0.2;
    return h * 0.5 + 0.5;
}

float nodesRipples(vec2 p, float t) {
    vec2 c = fract(p) - 0.5;
    float r = length(c);
    float w = sin(r * 40.0 - t * 6.0) * exp(-r * 3.0);
    return clamp(w * 0.5 + 0.5, 0.0, 1.0);
}

float nodesWaves(vec3 p, float t) {
    return nodesWaves(p.xz + p.y * 0.15, t);
}

float nodesRipples(vec3 p, float t) {
    return nodesRipples(p.xz + p.y * 0.1, t);
}

float nodesScanlines(vec2 uv) {
    return 0.5 + 0.5 * sin(uv.y * 800.0);
}

#endif // ONESTEP_NODES_NOISE_GLSL
