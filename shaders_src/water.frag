#version 450

layout(location = 0) in vec3 vWorldPos;
layout(location = 1) in vec3 vNormal;
layout(location = 2) in vec2 vUV;

layout(set = 0, binding = 0) uniform CameraUBO {
    mat4 view;
    mat4 proj;
    vec4 camPos;
    int tilesPerRow;
    int atlasSize;
    mat4 lightViewProj;
    vec4 shadowParams;
    mat4 invViewProj;
} cam;

layout(set = 0, binding = 8) uniform LightUBO {
    ivec4 counts;
    vec4 posRadius[8];
    vec4 colorIntensity[8];
    vec4 sunDirIntensity;
    vec4 sunColor;
    vec4 pointShadowParams[8];
    // x = IBL intensity (PBR pass only), y = IBL specular multiplier, z/w reserved
    vec4 iblParams;
} lights;

struct SpotLight {
    vec3 position;
    float coneCos;
    vec3 direction;
    float radius;
    vec3 color;
    float intensity;
    mat4 lightViewProj;
    int shadowIndex;
    float shadowBias;
    vec2 _pad;
};

layout(set = 0, binding = 9) readonly buffer SpotLightBuffer {
    SpotLight spots[];
};

layout(set = 0, binding = 10) uniform sampler2DShadow shadowMap;
layout(set = 0, binding = 12) uniform sampler2D reflectionMap;
layout(set = 0, binding = 13) uniform sampler2DArrayShadow spotShadowMaps;
layout(set = 0, binding = 14) uniform samplerCubeArrayShadow pointShadowMaps;

layout(set = 0, binding = 11) uniform WaterUBO {
    vec4 color;      // rgb = water colour, a = opacity
    vec4 waves;      // x amplitude, y frequency, z speed, w steepness
    vec4 placement;  // x centerX, y level, z centerZ, w size
    vec4 params;     // x roughness, y glint strength, z planar enabled, w time
    mat4 reflectionViewProj; // mirrored camera used to render reflectionMap
} water;

layout(location = 0) out vec4 outColor;

const float PI = 3.14159265359;
// Water has an IOR of about 1.33, giving a normal-incidence F0 near 0.02.
const vec3 WATER_F0 = vec3(0.02);

float sunShadow(vec3 worldPos, vec3 N, vec3 L) {
    if (cam.shadowParams.y < 0.5 || lights.sunDirIntensity.w <= 0.0) return 1.0;
    vec4 lc = cam.lightViewProj * vec4(worldPos + N * 0.04, 1.0);
    vec3 p = lc.xyz / lc.w;
    vec2 uv = p.xy * 0.5 + 0.5;
    float depth = p.z;
    if (depth < 0.0 || depth > 1.0 || uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) {
        return 1.0;
    }
    float bias = max(0.0008 * (1.0 - max(dot(N, L), 0.0)), 0.0003);
    return texture(shadowMap, vec3(uv, depth - bias));
}

float spotShadow(vec3 worldPos, vec3 N, vec3 L, SpotLight sp) {
    if (sp.shadowIndex < 0) return 1.0;
    vec4 lc = sp.lightViewProj * vec4(worldPos + N * 0.025, 1.0);
    vec3 p = lc.xyz / lc.w;
    vec2 uv = p.xy * 0.5 + 0.5;
    if (p.z < 0.0 || p.z > 1.0 || uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) {
        return 1.0;
    }
    float bias = sp.shadowBias + 0.0015 * (1.0 - max(dot(N, L), 0.0));
    return texture(spotShadowMaps, vec4(uv, float(sp.shadowIndex), p.z - bias));
}

float pointShadow(int slot, vec3 N, vec3 L) {
    vec4 params = lights.pointShadowParams[slot];
    if (params.x < 0.0) return 1.0;

    vec3 lightPos = lights.posRadius[slot].xyz;
    float dist = length(lightPos - vWorldPos);
    float nearPlane = max(params.z, 0.01);
    float farPlane = max(lights.posRadius[slot].w, nearPlane + 0.01);
    float depth = farPlane / (farPlane - nearPlane) * (1.0 - nearPlane / max(dist, nearPlane));
    float bias = params.y + 0.0025 * (1.0 - max(dot(N, L), 0.0));
    return texture(pointShadowMaps, vec4(-L, params.x), clamp(depth - bias, 0.0, 1.0));
}

/** Analytic slope of the same three-wave sum used in water.vert, plus fine ripples. */
vec2 waveSlope(vec2 p, float t) {
    float A = water.waves.x;
    float k = water.waves.y;
    float s = water.waves.z;

    float a = k * 0.41;
    float c3 = 0.35 * A * a * cos(a * (p.x + p.y) + s * 0.7 * t);
    float dx = A * k * cos(p.x * k + t * s) + c3;
    float dz = 0.6 * A * k * 0.73 * cos(p.y * k * 0.73 - t * s * 1.27) + c3;

    float r1 = cos(dot(p, vec2(4.1, 2.7)) + 1.9 * t) * 0.015;
    float r2 = cos(dot(p, vec2(-3.3, 5.2)) + 1.3 * t) * 0.010;
    dx += r1 * 4.1 - r2 * 3.3;
    dz += r1 * 2.7 + r2 * 5.2;
    return vec2(dx, dz);
}

float distributionGGX(vec3 N, vec3 H, float roughness) {
    float a = roughness * roughness;
    float a2 = a * a;
    float NdotH = max(dot(N, H), 0.0);
    float NdotH2 = NdotH * NdotH;
    float denom = NdotH2 * (a2 - 1.0) + 1.0;
    return a2 / max(PI * denom * denom, 1e-5);
}

float geometrySchlickGGX(float NdotV, float roughness) {
    float r = roughness + 1.0;
    float k = (r * r) / 8.0;
    return NdotV / max(NdotV * (1.0 - k) + k, 1e-5);
}

float geometrySmith(vec3 N, vec3 V, vec3 L, float roughness) {
    return geometrySchlickGGX(max(dot(N, V), 0.0), roughness)
         * geometrySchlickGGX(max(dot(N, L), 0.0), roughness);
}

vec3 fresnelSchlick(float cosTheta, vec3 F0) {
    return F0 + (vec3(1.0) - F0) * pow(clamp(1.0 - cosTheta, 0.0, 1.0), 5.0);
}

/** Small roughness-dependent blur of the planar reflection (no SSR involved). */
vec3 sampleReflection(vec2 uv, float roughness) {
    vec3 c = texture(reflectionMap, uv).rgb;
    if (roughness <= 0.03) return c;
    float r = roughness * 0.035;
    vec2 dx = vec2(r, 0.0);
    vec2 dy = vec2(0.0, r * 1.6); // half-res target: taller texel footprint
    vec3 sum = c * 2.0
        + texture(reflectionMap, clamp(uv + dx, vec2(0.0), vec2(1.0))).rgb
        + texture(reflectionMap, clamp(uv - dx, vec2(0.0), vec2(1.0))).rgb
        + texture(reflectionMap, clamp(uv + dy, vec2(0.0), vec2(1.0))).rgb
        + texture(reflectionMap, clamp(uv - dy, vec2(0.0), vec2(1.0))).rgb;
    return sum / 6.0;
}

/** Direct PBR contribution from one light. No environment term: the sky is empty. */
void addDirectLight(vec3 L, vec3 radiance, float visibility, vec3 N, vec3 V,
                    vec3 baseColor, float roughness, float glintStrength,
                    inout vec3 direct) {
    float NdotL = max(dot(N, L), 0.0);
    if (NdotL <= 0.0 || visibility <= 0.0) return;

    vec3 H = V + L;
    if (dot(H, H) < 1e-6) return;
    H = normalize(H);

    float NdotV = max(dot(N, V), 1e-4);
    float NDF = distributionGGX(N, H, roughness);
    float G = geometrySmith(N, V, L, roughness);
    vec3 F = fresnelSchlick(max(dot(H, V), 0.0), WATER_F0);
    vec3 specular = (NDF * G * F) / (4.0 * NdotV * NdotL + 1e-4) * glintStrength;

    // Water absorbs most diffuse light; the rest is tinted by the water colour.
    vec3 kD = (vec3(1.0) - F) * 0.35;
    direct += (kD * baseColor / PI + specular) * radiance * NdotL * visibility;
}

void main() {
    float t = water.params.w;
    float ripple = sin(vWorldPos.x * 1.3 + t * 1.7) * sin(vWorldPos.z * 1.1 - t * 1.3);

    // Per-pixel world-space slope gives visible ripples even across a large plane.
    vec2 sl = waveSlope(vWorldPos.xz, t);
    vec3 N = normalize(vec3(-sl.x * water.waves.w, 1.0, -sl.y * water.waves.w));
    vec3 V = normalize(cam.camPos.xyz - vWorldPos);

    float roughness = clamp(water.params.x, 0.02f, 0.65f);
    float glintStrength = max(water.params.y, 0.0f);
    vec3 baseColor = max(water.color.rgb * (0.90f + 0.10f * ripple), vec3(0.0f));
    vec3 direct = vec3(0.0f);

    vec3 sunL = normalize(lights.sunDirIntensity.xyz);
    float sunIntensity = max(lights.sunDirIntensity.w, 0.0f);
    if (sunIntensity > 0.0f) {
        vec3 sunRadiance = lights.sunColor.rgb * sunIntensity;
        addDirectLight(sunL, sunRadiance, sunShadow(vWorldPos, N, sunL),
                       N, V, baseColor, roughness, glintStrength, direct);
    }

    int count = min(lights.counts.x, 8);
    for (int i = 0; i < count; i++) {
        vec3 toLight = lights.posRadius[i].xyz - vWorldPos;
        float dist = length(toLight);
        if (dist > lights.posRadius[i].w) continue;
        vec3 L = toLight / max(dist, 0.0001);
        float d = dist / max(lights.posRadius[i].w, 0.001);
        float window = clamp(1.0 - d * d * d * d, 0.0, 1.0);
        float attenuation = window * window / (dist * dist + 1.0);
        vec3 radiance = lights.colorIntensity[i].rgb
                      * lights.colorIntensity[i].w * attenuation;
        addDirectLight(L, radiance, pointShadow(i, N, L),
                       N, V, baseColor, roughness, glintStrength, direct);
    }

    int spotCount = min(lights.counts.y, 16);
    for (int i = 0; i < spotCount; i++) {
        SpotLight sp = spots[i];
        vec3 toLight = sp.position - vWorldPos;
        float dist = length(toLight);
        if (dist > sp.radius) continue;
        vec3 L = toLight / max(dist, 0.0001);
        if (dot(-L, sp.direction) < sp.coneCos) continue;
        float d = dist / max(sp.radius, 0.001);
        float window = clamp(1.0 - d * d * d * d, 0.0, 1.0);
        float attenuation = window * window / (dist * dist + 1.0);
        vec3 radiance = sp.color * sp.intensity * attenuation;
        addDirectLight(L, radiance, spotShadow(vWorldPos, N, L, sp),
                       N, V, baseColor, roughness, glintStrength, direct);
    }

    // Planar reflection: project the water fragment from the mirrored camera
    // into the offscreen scene image. The debug modes below expose what the
    // water shader actually sees, so a black mirror or bad UVs are obvious.
    vec2 reflUv = vec2(0.0f);
    bool hasRefl = false;
    if (water.params.z > 0.5f) {
        vec4 reflClip = water.reflectionViewProj * vec4(vWorldPos, 1.0f);
        if (reflClip.w > 0.0f) {
            reflUv = reflClip.xy / reflClip.w * 0.5f + 0.5f;
            reflUv += vec2(sl.x, sl.y) * (0.006f + roughness * 0.02f);
            reflUv = clamp(reflUv, vec2(0.002f), vec2(0.998f));
            hasRefl = true;
        }
    }

    if (water.params.z > 2.5f) { // debug: projected UVs as RG
        outColor = vec4(hasRefl ? reflUv : vec2(0.0f), 0.0f, 1.0f);
        return;
    }
    if (water.params.z > 1.5f) { // debug: raw mirror texture, no Fresnel
        outColor = vec4(hasRefl ? texture(reflectionMap, reflUv).rgb : vec3(1.0f, 0.0f, 0.0f), 1.0f);
        return;
    }

    vec3 reflected = vec3(0.0f);
    float reflectMask = 0.0f;
    if (hasRefl) {
        vec3 F = fresnelSchlick(max(dot(N, V), 0.0f), WATER_F0);
        reflected = sampleReflection(reflUv, roughness) * F;
        reflectMask = clamp(dot(F, vec3(0.33333f)), 0.0f, 1.0f);
    }

    // Tinted transmitted light stands in for refraction; the background still
    // comes through via the water surface's alpha blend.
    vec3 body = baseColor * vec3(0.22f) * (1.0f - reflectMask);
    outColor = vec4(direct + reflected + body, water.color.a);
}
