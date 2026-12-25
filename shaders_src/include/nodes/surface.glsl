#ifndef ONESTEP_NODES_SURFACE_GLSL
#define ONESTEP_NODES_SURFACE_GLSL

// M5 node library: lighting / surface helpers.
// This file intentionally does NOT include lighting.glsl: it declares no UBOs
// or descriptor bindings and only operates on values supplied by the caller.

float nodesFresnel(vec3 N, vec3 V, float power) {
    float ndv = clamp(dot(normalize(N), normalize(V)), 0.0, 1.0);
    return pow(1.0 - ndv, max(power, 0.001));
}

float nodesRim(vec3 N, vec3 V, float power) {
    float ndv = clamp(dot(normalize(N), normalize(V)), 0.0, 1.0);
    return pow(1.0 - ndv, max(power, 0.001)) * smoothstep(0.0, 0.35, ndv);
}

float nodesLambert(vec3 N, vec3 L) {
    return max(dot(normalize(N), normalize(L)), 0.0);
}

float nodesHalfLambert(vec3 N, vec3 L) {
    float d = dot(normalize(N), normalize(L)) * 0.5 + 0.5;
    return clamp(d, 0.0, 1.0) * clamp(d, 0.0, 1.0);
}

float nodesPhong(vec3 N, vec3 L, vec3 V, float shininess) {
    vec3 n = normalize(N), l = normalize(L), v = normalize(V);
    vec3 r = reflect(-l, n);
    return pow(max(dot(r, v), 0.0), max(shininess, 1.0));
}

float nodesBlinn(vec3 N, vec3 L, vec3 V, float shininess) {
    vec3 n = normalize(N), l = normalize(L), v = normalize(V);
    vec3 h = normalize(l + v + vec3(1e-6));
    return pow(max(dot(n, h), 0.0), max(shininess, 1.0));
}

float nodesGgxDistribution(vec3 N, vec3 H, float roughness) {
    float a = clamp(roughness, 0.04, 1.0);
    float a2 = a * a;
    float ndh = max(dot(normalize(N), normalize(H)), 0.0);
    float d = ndh * ndh * (a2 - 1.0) + 1.0;
    return a2 / max(3.14159265359 * d * d, 1e-5);
}

float nodesGgxGeometry(vec3 N, vec3 V, float roughness) {
    float r = clamp(roughness, 0.04, 1.0) + 1.0;
    float k = (r * r) / 8.0;
    float ndv = max(dot(normalize(N), normalize(V)), 0.0);
    return ndv / max(ndv * (1.0 - k) + k, 1e-5);
}

// Specular response with F0 = 0.04; output is approximately 0..1 for LDR inputs.
float nodesGgx(vec3 N, vec3 L, vec3 V, float roughness) {
    vec3 n = normalize(N), l = normalize(L), v = normalize(V);
    vec3 h = normalize(l + v + vec3(1e-6));
    float ndl = max(dot(n, l), 0.0);
    float ndv = max(dot(n, v), 0.0);
    float ndh = max(dot(n, h), 0.0);
    float vdh = max(dot(v, h), 0.0);
    float f = 0.04 + 0.96 * pow(1.0 - vdh, 5.0);
    float d = nodesGgxDistribution(n, h, roughness);
    float g = nodesGgxGeometry(n, v, roughness) * nodesGgxGeometry(n, l, roughness);
    return clamp(d * g * f / max(4.0 * ndv * ndl, 1e-4), 0.0, 1.0);
}

float nodesToon(float ndotl, int steps) {
    float n = float(clamp(steps, 2, 8));
    float x = clamp(ndotl, 0.0, 1.0) * n;
    return (floor(x) + smoothstep(0.85, 1.0, fract(x))) / n;
}

vec3 nodesToonRamp(float ndotl, sampler2D rampTex) {
    return texture(rampTex, vec2(clamp(ndotl, 0.0, 1.0), 0.5)).rgb;
}

vec3 nodesMatcap(vec3 N, sampler2D tex) {
    vec3 n = normalize(N);
    vec2 uv = n.xy / max(abs(n.z) + 1.0, 0.001) * 0.5 + 0.5;
    return texture(tex, clamp(uv, vec2(0.0), vec2(1.0))).rgb;
}

vec3 nodesFakeSss(vec3 N, vec3 L, vec3 V, float thickness, vec3 color) {
    vec3 n = normalize(N), l = normalize(L), v = normalize(V);
    float wrap = clamp((dot(n, l) + 0.5) / 1.5, 0.0, 1.0);
    float back = pow(clamp(dot(v, -l), 0.0, 1.0), 3.0);
    float trans = clamp(1.0 - thickness, 0.0, 1.0);
    return max(color, vec3(0.0)) * (wrap * 0.35 + back * trans);
}

vec3 nodesTranslucency(vec3 N, vec3 L, vec3 V, float thickness, vec3 color) {
    vec3 n = normalize(N), l = normalize(L), v = normalize(V);
    float back = pow(clamp(dot(-n, l), 0.0, 1.0), 2.0) * clamp(dot(-v, l), 0.0, 1.0);
    float atten = exp(-max(thickness, 0.0) * 2.0);
    return max(color, vec3(0.0)) * back * atten;
}

float nodesAnisotropic(vec3 N, vec3 L, vec3 V, vec3 T, float roughness, float aniso) {
    vec3 n = normalize(N), l = normalize(L), v = normalize(V);
    vec3 t = normalize(T - n * dot(n, T) + vec3(1e-6));
    vec3 b = cross(n, t);
    vec3 h = normalize(l + v + vec3(1e-6));
    float ax = max(roughness * (1.0 + max(aniso, 0.0)), 0.02);
    float ay = max(roughness * (1.0 - clamp(aniso, 0.0, 0.98)), 0.02);
    float hx = dot(h, t) / ax, hy = dot(h, b) / ay, hz = max(dot(h, n), 1e-3);
    float d = hx * hx + hy * hy + hz * hz;
    return clamp(1.0 / max(3.14159265359 * ax * ay * d * d, 1e-4), 0.0, 1.0);
}

// Fragment-stage only: dFdx/dFdy require a fragment shader.
vec3 nodesNormalFromHeight(float height, vec2 uv, float strength) {
    vec2 duvdx = dFdx(uv), duvdy = dFdy(uv);
    float dhdx = dFdx(height), dhdy = dFdy(height);
    float sx = dhdx / max(length(duvdx), 1e-5);
    float sy = dhdy / max(length(duvdy), 1e-5);
    return normalize(vec3(-sx * max(strength, 0.0), -sy * max(strength, 0.0), 1.0));
}

vec3 nodesNormalBlend(vec3 a, vec3 b) {
    return normalize(vec3(a.xy + b.xy, max(a.z * b.z, 1e-4)));
}

vec3 nodesUnpackNormal(vec4 texel) {
    return normalize(texel.xyz * 2.0 - 1.0 + vec3(1e-6));
}

mat3 nodesTbn(vec3 N, vec3 T) {
    vec3 n = normalize(N);
    vec3 t = normalize(T - n * dot(n, T) + vec3(1e-6));
    vec3 b = normalize(cross(n, t));
    return mat3(t, b, n);
}

vec3 nodesWorldNormalFromTangent(vec3 n, mat3 tbn) {
    return normalize(tbn * normalize(n));
}

vec3 nodesWetAlbedo(vec3 albedo, float amount) {
    return max(albedo, vec3(0.0)) * (1.0 - 0.55 * clamp(amount, 0.0, 1.0));
}

float nodesWetRoughness(float roughness, float amount) {
    return mix(clamp(roughness, 0.04, 1.0), 0.08, clamp(amount, 0.0, 1.0));
}

vec3 nodesSnowCover(vec3 N, float amount, vec3 snowColor) {
    float up = smoothstep(0.35, 0.85, normalize(N).y);
    return max(snowColor, vec3(0.0)) * (up * clamp(amount, 0.0, 1.0));
}

vec3 nodesMoss(vec3 N, float noise, float amount, vec3 mossColor) {
    float up = smoothstep(-0.1, 0.6, normalize(N).y);
    float mask = smoothstep(0.35, 0.75, clamp(noise, 0.0, 1.0)) * up * clamp(amount, 0.0, 1.0);
    return max(mossColor, vec3(0.0)) * mask;
}

float nodesDirtAtBase(float worldY, float height) {
    return 1.0 - smoothstep(0.0, max(height, 1e-3), worldY);
}

// Cheap derivative-based curvature / edge estimate. dFdx/dFdy require a
// fragment shader; curvature can be any geometric scalar (N.y, height, AO...).
float nodesEdgeWear(float curvature, float noise) {
    float dx = dFdx(curvature);
    float dy = dFdy(curvature);
    float variation = length(vec2(dx, dy));
    float c = abs(curvature) + variation * 4.0;
    float n = clamp(noise, 0.0, 1.0);
    return smoothstep(0.25, 0.75, c * (0.7 + 0.6 * n));
}

float nodesAo(float cavity, float noise) {
    return clamp(1.0 - clamp(cavity, 0.0, 1.0) * (0.6 + 0.4 * clamp(noise, 0.0, 1.0)), 0.0, 1.0);
}

vec3 nodesHeightBlend(vec3 a, float ha, vec3 b, float hb, float t) {
    float k = clamp(t, 0.0, 1.0) * 0.25 + 0.375;
    float wa = max(clamp((ha + k) / max(ha + hb + 1e-4, 1e-4), 0.0, 1.0), 1e-4);
    float wb = max(clamp((hb + 1.0 - k) / max(ha + hb + 1e-4, 1e-4), 0.0, 1.0), 1e-4);
    return (a * wa + b * wb) / (wa + wb);
}

vec3 nodesTriplanarBlend(vec3 sx, vec3 sy, vec3 sz, vec3 N, float sharpness) {
    vec3 w = pow(abs(normalize(N)), vec3(max(sharpness, 0.1)));
    w /= max(w.x + w.y + w.z, 1e-5);
    return sx * w.x + sy * w.y + sz * w.z;
}

vec4 nodesTriplanarBlend(vec4 sx, vec4 sy, vec4 sz, vec3 N, float sharpness) {
    vec3 w = pow(abs(normalize(N)), vec3(max(sharpness, 0.1)));
    w /= max(w.x + w.y + w.z, 1e-5);
    return sx * w.x + sy * w.y + sz * w.z;
}

#endif // ONESTEP_NODES_SURFACE_GLSL
