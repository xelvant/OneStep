#ifndef ONESTEP_NODES_MISC_GLSL
#define ONESTEP_NODES_MISC_GLSL

// M5 node library: effects and time helpers.
// nodesHologram calls nodesScanlines, nodesFlicker calls nodesHash11 and
// nodesFilmGrain-style jitter: callers must include noise.glsl as well.

vec4 nodesHologram(vec3 color, vec2 uv, float t, float density) {
    float scan = nodesScanlines(uv + vec2(0.0, t * 0.05));
    float stripes = 0.55 + 0.45 * scan;
    float flicker = 0.9 + 0.1 * sin(t * 37.0);
    float edge = 1.0 - smoothstep(0.35, 0.5, abs(fract(uv.y * max(density, 1.0) - t * 0.2) - 0.5));
    float alpha = clamp(stripes * flicker + edge * 0.25, 0.0, 1.0);
    return vec4(max(color, vec3(0.0)) * (stripes + edge * 0.4), alpha);
}

vec4 nodesDissolve(vec2 uv, float noise, float amount, vec3 edgeColor) {
    float n = clamp(noise, 0.0, 1.0);
    float a = clamp(amount, 0.0, 1.0);
    float keep = smoothstep(a - 0.08, a + 0.08, n);
    float edge = (1.0 - smoothstep(0.0, 0.12, abs(n - a))) * step(0.001, a) * step(a, 0.999);
    return vec4(max(edgeColor, vec3(0.0)) * edge, keep);
}

vec4 nodesDissolveDefault(vec2 uv, float noise, float amount) {
    return nodesDissolve(uv, noise, amount, vec3(0.2, 0.8, 1.0));
}

vec4 nodesForceField(vec2 uv, float t, vec3 color, float density) {
    vec2 p = uv * 2.0 - 1.0;
    float r = length(p);
    float grid = nodesScanlines(uv * max(density, 1.0) + vec2(t * 0.03, 0.0));
    float ripple = 0.5 + 0.5 * sin(r * 18.0 - t * 5.0);
    float alpha = clamp(grid * 0.35 + ripple * 0.45 + (1.0 - r) * 0.2, 0.0, 1.0);
    return vec4(max(color, vec3(0.0)) * (0.5 + alpha), alpha);
}

vec4 nodesEnergyShield(vec2 uv, float t, vec3 color, float intensity) {
    vec2 p = uv * 2.0 - 1.0;
    float r = length(p);
    float a = atan(p.y, p.x);
    float bands = 0.5 + 0.5 * sin(a * 12.0 + t * 3.0 + r * 14.0);
    float hexish = nodesScanlines(vec2(a / 6.28318530718 + 0.5, r + t * 0.06));
    float k = clamp(intensity, 0.0, 2.0);
    float alpha = clamp((bands * 0.5 + hexish * 0.5) * k * (1.0 - smoothstep(0.7, 1.0, r)), 0.0, 1.0);
    return vec4(max(color, vec3(0.0)) * (0.6 + bands * 0.8), alpha);
}

float nodesPulse(float t, float speed) {
    return 0.5 + 0.5 * sin(t * max(speed, 0.0) * 6.28318530718);
}

float nodesFlicker(float t, float seed) {
    float frame = floor(t * 24.0);
    float h = nodesHash11(frame + seed * 91.7);
    return 0.75 + 0.25 * h;
}

float nodesSawtooth(float t) { return fract(t); }
float nodesTriangleWave(float t) { return 1.0 - abs(fract(t) * 2.0 - 1.0); }
float nodesSquare(float t) { return step(0.5, fract(t)); }

// Easing id mapping (Easing enum ordinal): 0 LINEAR, 1..3 QUAD, 4..6 CUBIC,
// 7 SMOOTHSTEP, 8 BOUNCE_OUT, 9 ELASTIC_OUT. t is clamped to 0..1.
float nodesEasing(float t, int mode) {
    float x = clamp(t, 0.0, 1.0);
    int m = clamp(mode, 0, 9);
    if (m == 0) return x;
    if (m == 1) return x * x;
    if (m == 2) return 1.0 - (1.0 - x) * (1.0 - x);
    if (m == 3) return x < 0.5 ? 2.0 * x * x : 1.0 - pow(-2.0 * x + 2.0, 2.0) * 0.5;
    if (m == 4) return x * x * x;
    if (m == 5) return 1.0 - pow(1.0 - x, 3.0);
    if (m == 6) return x < 0.5 ? 4.0 * x * x * x : 1.0 - pow(-2.0 * x + 2.0, 3.0) * 0.5;
    if (m == 7) return x * x * (3.0 - 2.0 * x);
    if (m == 8) {
        float n = 7.5625, d = 2.75;
        if (x < 1.0 / d) return n * x * x;
        if (x < 2.0 / d) { x -= 1.5 / d; return n * x * x + 0.75; }
        if (x < 2.5 / d) { x -= 2.25 / d; return n * x * x + 0.9375; }
        x -= 2.625 / d;
        return n * x * x + 0.984375;
    }
    if (x <= 0.0) return 0.0;
    if (x >= 1.0) return 1.0;
    float p = 0.3;
    return pow(2.0, -10.0 * x) * sin((x - p / 4.0) * (6.28318530718 / p)) + 1.0;
}

#endif // ONESTEP_NODES_MISC_GLSL
