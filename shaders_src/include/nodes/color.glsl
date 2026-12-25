#ifndef ONESTEP_NODES_COLOR_GLSL
#define ONESTEP_NODES_COLOR_GLSL

// M5 node library: colour conversion, grading, palette and blending.
// Colours are linear RGB unless a function name says otherwise.

float nodesLuma(vec3 c) {
    return dot(clamp(c, 0.0, 1.0), vec3(0.2126, 0.7152, 0.0722));
}

vec3 nodesRgbToHsv(vec3 c) {
    c = clamp(c, 0.0, 1.0);
    float mx = max(c.r, max(c.g, c.b));
    float mn = min(c.r, min(c.g, c.b));
    float d = mx - mn;
    float h = 0.0;
    if (d > 1e-5) {
        if (mx == c.r) h = mod((c.g - c.b) / d, 6.0);
        else if (mx == c.g) h = (c.b - c.r) / d + 2.0;
        else h = (c.r - c.g) / d + 4.0;
    }
    return vec3(h / 6.0, mx > 1e-5 ? d / mx : 0.0, mx);
}

vec3 nodesHsvToRgb(vec3 hsv) {
    float h = fract(hsv.x) * 6.0;
    float s = clamp(hsv.y, 0.0, 1.0);
    float v = clamp(hsv.z, 0.0, 1.0);
    vec3 c = clamp(vec3(abs(h - 3.0) - 1.0, 2.0 - abs(h - 2.0), 2.0 - abs(h - 4.0)), 0.0, 1.0);
    return v * mix(vec3(1.0), c, s);
}

vec3 nodesHueShift(vec3 c, float degrees) {
    vec3 hsv = nodesRgbToHsv(c);
    hsv.x = fract(hsv.x + degrees / 360.0);
    return nodesHsvToRgb(hsv);
}

vec3 nodesSaturation(vec3 c, float f) {
    return clamp(mix(vec3(nodesLuma(c)), c, f), 0.0, 1.0);
}

vec3 nodesContrast(vec3 c, float f) {
    return clamp((c - 0.5) * max(f, 0.0) + 0.5, 0.0, 1.0);
}

vec3 nodesBrightness(vec3 c, float f) {
    return clamp(c * max(f, 0.0), 0.0, 1.0);
}

vec3 nodesLevels(vec3 c, vec2 inRange, vec2 outRange, float gamma) {
    vec2 inR = vec2(min(inRange.x, inRange.y - 1e-4), max(inRange.y, inRange.x + 1e-4));
    vec3 t = clamp((c - inR.x) / max(inR.y - inR.x, 1e-5), 0.0, 1.0);
    t = pow(t, vec3(max(gamma, 1e-3)));
    return clamp(mix(vec3(outRange.x), vec3(outRange.y), t), 0.0, 1.0);
}

vec3 nodesInvert(vec3 c) { return 1.0 - clamp(c, 0.0, 1.0); }
vec3 nodesInvert(vec3 c, float amount) { return mix(c, 1.0 - c, clamp(amount, 0.0, 1.0)); }

vec3 nodesDesaturate(vec3 c, float amount) {
    return mix(c, vec3(nodesLuma(c)), clamp(amount, 0.0, 1.0));
}

vec3 nodesGrayscale(vec3 c) { return vec3(nodesLuma(c)); }

vec3 nodesPosterize(vec3 c, int steps) {
    float n = float(clamp(steps, 2, 16));
    return floor(clamp(c, 0.0, 1.0) * n) / n;
}

vec3 nodesThreshold(vec3 c, float t) {
    return step(max(t, 0.0), c);
}

vec3 nodesTint(vec3 c, vec3 tintColor) { return c * max(tintColor, vec3(0.0)); }
vec3 nodesColorize(vec3 c, vec3 color) { return color * nodesLuma(c); }
vec3 nodesColorize(float c, vec3 color) { return color * clamp(c, 0.0, 1.0); }

// Gradient is a sampler2D strip; value is clamped to 0..1 and sampled along x.
vec4 nodesGradientMap(float value, sampler2D gradient) {
    return texture(gradient, vec2(clamp(value, 0.0, 1.0), 0.5));
}
vec3 nodesGradientMapRgb(float value, sampler2D gradient) {
    return nodesGradientMap(value, gradient).rgb;
}

// Blend mode ids match BlendMode.ordinal() in the documented order.
float nodesBlendChannel(float a, float b, int mode) {
    a = clamp(a, 0.0, 1.0);
    b = clamp(b, 0.0, 1.0);
    if (mode == 0) return a * b;                                             // MULTIPLY
    if (mode == 1) return 1.0 - (1.0 - a) * (1.0 - b);                       // SCREEN
    if (mode == 2) return a < 0.5 ? 2.0 * a * b : 1.0 - 2.0 * (1.0 - a) * (1.0 - b); // OVERLAY
    if (mode == 3) {                                                         // SOFT_LIGHT
        float d = b <= 0.5 ? b : sqrt(max(b, 0.0));
        float m = b <= 0.5 ? 2.0 * a - 1.0 : 2.0 * a - 1.0;
        return a + m * (d - a) * (1.0 - abs(2.0 * a - 1.0));
    }
    if (mode == 4) return b < 0.5 ? 2.0 * a * b : 1.0 - 2.0 * (1.0 - a) * (1.0 - b); // HARD_LIGHT
    if (mode == 5) return min(1.0, a + b);                                   // ADD
    if (mode == 6) return max(0.0, a - b);                                   // SUBTRACT
    if (mode == 7) return abs(a - b);                                        // DIFFERENCE
    if (mode == 8) return min(1.0, a / max(1.0 - b, 1e-4));                  // DODGE
    if (mode == 9) return 1.0 - min(1.0, (1.0 - a) / max(b, 1e-4));          // BURN
    if (mode == 10) return max(a, b);                                        // LIGHTEN
    return min(a, b);                                                        // DARKEN
}

vec3 nodesBlend(vec3 a, vec3 b, int mode) {
    int m = clamp(mode, 0, 11);
    return vec3(nodesBlendChannel(a.r, b.r, m),
                nodesBlendChannel(a.g, b.g, m),
                nodesBlendChannel(a.b, b.b, m));
}

vec4 nodesBlend(vec4 a, vec4 b, int mode) {
    int m = clamp(mode, 0, 11);
    return vec4(nodesBlendChannel(a.r, b.r, m),
                nodesBlendChannel(a.g, b.g, m),
                nodesBlendChannel(a.b, b.b, m),
                nodesBlendChannel(a.a, b.a, m));
}

vec3 nodesPalette(float t, vec3 a, vec3 b, vec3 c, vec3 d) {
    float x = clamp(t, 0.0, 1.0) * 3.0;
    vec3 s0 = mix(a, b, clamp(x, 0.0, 1.0));
    vec3 s1 = mix(b, c, clamp(x - 1.0, 0.0, 1.0));
    vec3 s2 = mix(c, d, clamp(x - 2.0, 0.0, 1.0));
    return x < 1.0 ? s0 : (x < 2.0 ? s1 : s2);
}

// lutTex is a 256x16 RGB strip: red selects x, blue selects one of 16 rows.
vec3 nodesLut(vec3 color, sampler2D lutTex) {
    vec3 c = clamp(color, 0.0, 1.0);
    float b = c.b * 15.0;
    float i0 = floor(b);
    float i1 = min(i0 + 1.0, 15.0);
    float f = b - i0;
    vec3 lo = texture(lutTex, vec2(c.r, (i0 + 0.5) / 16.0)).rgb;
    vec3 hi = texture(lutTex, vec2(c.r, (i1 + 0.5) / 16.0)).rgb;
    return mix(lo, hi, f);
}

vec3 nodesToLinear(vec3 c) {
    c = clamp(c, 0.0, 1.0);
    vec3 lo = c / 12.92;
    vec3 hi = pow((c + 0.055) / 1.055, vec3(2.4));
    return mix(lo, hi, step(vec3(0.04045), c));
}

vec3 nodesToSrgb(vec3 c) {
    c = max(c, vec3(0.0));
    vec3 lo = c * 12.92;
    vec3 hi = 1.055 * pow(min(c, vec3(1.0)), vec3(1.0 / 2.4)) - 0.055;
    return clamp(mix(lo, hi, step(vec3(0.0031308), c)), 0.0, 1.0);
}

// Rough Planckian fit, valid 1000..12000 K (clamped outside that range).
vec3 nodesTemperature(float kelvin) {
    float t = clamp(kelvin, 1000.0, 12000.0) / 100.0;
    float r = t <= 66.0 ? 1.0 : clamp(329.698727446 / pow(t - 60.0, 0.1332047592), 0.0, 1.0);
    float g = t <= 66.0 ? clamp(99.4708025861 * log(max(t, 1.0)) - 161.1195681661, 0.0, 1.0) / 255.0
                        : clamp(288.1221695283 / pow(t - 60.0, 0.0755148492), 0.0, 1.0);
    float b = t >= 66.0 ? 1.0 : (t <= 19.0 ? 0.0 : clamp(138.5177312231 * log(max(t - 10.0, 1.0)) - 305.0447927307, 0.0, 1.0) / 255.0);
    return vec3(r, g, b);
}

vec3 nodesTonemapAces(vec3 c) {
    const float a = 2.51, b = 0.03, cc = 2.43, d = 0.59, e = 0.14;
    vec3 x = max(c, vec3(0.0));
    return clamp((x * (a * x + b)) / (x * (cc * x + d) + e), 0.0, 1.0);
}

// AgX-style highlight roll-off: ACES fit plus progressive highlight desaturation.
vec3 nodesTonemapAgx(vec3 c) {
    vec3 x = max(c, vec3(0.0));
    vec3 mapped = nodesTonemapAces(x);
    float l = dot(mapped, vec3(0.2126, 0.7152, 0.0722));
    float desat = smoothstep(0.55, 1.0, l) * 0.35;
    return clamp(mix(mapped, vec3(l), desat) * 0.96, 0.0, 1.0);
}

#endif // ONESTEP_NODES_COLOR_GLSL
