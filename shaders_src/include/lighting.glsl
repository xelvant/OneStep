#ifndef ONESTEP_LIGHTING_GLSL
#define ONESTEP_LIGHTING_GLSL

// Shared world-lighting contract. Include this after #version and after
// #extension GL_GOOGLE_include_directive : require.
//
// Optional switches (define before including):
//   LIGHTING_NO_VERTEX_LIGHT          omit the cheap vertex-light helper
//   LIGHTING_ENABLE_FOG               expose fog/volumetric inputs and helpers
//   LIGHTING_ENABLE_HEMISPHERE_AMBIENT expose hemisphere ambient helper
//
// The default configuration is intentionally identical to the historical
// shader.frag: point + spot + sun PBR, shadow maps and optional split-sum IBL.

const float PI = 3.14159265359;
const int MAX_MATERIALS = 256;
const float MAX_REFLECTION_LOD = 4.0;

layout(set = 0, binding = 0) uniform CameraUBO {
    mat4 view;            // 0
    mat4 proj;            // 64
    vec4 camPos;          // 128
    int tilesPerRow;      // 144
    int atlasSize;        // 148
    mat4 lightViewProj;   // 160
    vec4 shadowParams;    // 224: x bias, y enabled, z extent, w unused
    mat4 invViewProj;     // 240
    vec4 renderFlags;     // 304: x = PBR enabled, y/z/w reserved
} cam;

layout(set = 0, binding = 8) uniform LightUBO {
    ivec4 counts;
    vec4 posRadius[8];          // xyz = position, w = radius
    vec4 colorIntensity[8];     // rgb = colour, a = intensity
    vec4 sunDirIntensity;       // xyz = direction toward the sun, w = intensity
    vec4 sunColor;
    vec4 pointShadowParams[8];  // x = cube layer, y = bias, z = near, w = unused
    // x = IBL intensity, y = IBL specular multiplier, z/w reserved
    vec4 iblParams;
} lights;

// 128-byte stride, matching Renderer.writeLightData():
// 48 bytes of light data + 64-byte light view-projection + shadow parameters.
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
layout(set = 0, binding = 13) uniform sampler2DArrayShadow spotShadowMaps;
layout(set = 0, binding = 14) uniform samplerCubeArrayShadow pointShadowMaps;
layout(set = 0, binding = 15) uniform samplerCube irradianceMap;
layout(set = 0, binding = 16) uniform samplerCube prefilteredEnvMap;
layout(set = 0, binding = 17) uniform sampler2D brdfLut;

#ifdef LIGHTING_ENABLE_FOG
// Optional. Renderer bind 11 is the legacy water UBO; enable this switch only
// in a pipeline whose descriptor set supplies a matching FogUBO there.
layout(set = 0, binding = 11) uniform FogUBO {
    vec4 colorAndDensity;  // rgb = fog colour, a = density
    vec4 rangeAndHeight;   // x = start, y = end, z = height falloff, w = volumetric strength
} fog;
#endif

float DistributionGGX(vec3 N, vec3 H, float roughness) {
    float a = roughness * roughness, a2 = a * a;
    float NdotH = max(dot(N, H), 0.0);
    float d = NdotH * NdotH * (a2 - 1.0) + 1.0;
    return a2 / (PI * d * d + 0.0001);
}
float GeometrySchlickGGX(float NdotX, float roughness) {
    float r = roughness + 1.0, k = (r * r) / 8.0;
    return NdotX / (NdotX * (1.0 - k) + k + 0.0001);
}
float GeometrySmith(float NdotV, float NdotL, float roughness) {
    return GeometrySchlickGGX(NdotV, roughness) * GeometrySchlickGGX(NdotL, roughness);
}
vec3 fresnelSchlick(float cosTheta, vec3 F0) {
    return F0 + (1.0 - F0) * pow(clamp(1.0 - cosTheta, 0.0, 1.0), 5.0);
}

/** Hardware-PCF lookup into the sun's depth map. Returns 1.0 when unshadowed. */
float sunShadow(vec3 worldPos, vec3 N, vec3 sunL) {
    if (cam.shadowParams.y < 0.5 || lights.sunDirIntensity.w <= 0.0) return 1.0;
    vec4 lc = cam.lightViewProj * vec4(worldPos + N * 0.035, 1.0);
    vec3 p = lc.xyz / lc.w;
    vec2 uv = p.xy * 0.5 + 0.5;
    float depth = p.z; // light projection uses the same 0..1 Z convention as Vulkan
    if (depth < 0.0 || depth > 1.0 || uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) {
        return 1.0;
    }
    float bias = max(0.0012 * (1.0 - max(dot(N, sunL), 0.0)), 0.0004);
    return texture(shadowMap, vec3(uv, depth - bias));
}

/** Hardware-PCF lookup into a spotlight's layer of the 2D shadow array. */
float spotShadow(vec3 worldPos, vec3 N, vec3 L, SpotLight sp) {
    if (sp.shadowIndex < 0) return 1.0;
    vec4 lc = sp.lightViewProj * vec4(worldPos + N * 0.025, 1.0);
    vec3 p = lc.xyz / max(abs(lc.w), 0.00001) * sign(lc.w);
    vec2 uv = p.xy * 0.5 + 0.5;
    float depth = p.z;
    if (depth < 0.0 || depth > 1.0 || uv.x < 0.0 || uv.x > 1.0
            || uv.y < 0.0 || uv.y > 1.0) return 1.0;
    float bias = sp.shadowBias + 0.0015 * (1.0 - max(dot(N, L), 0.0));
    return texture(spotShadowMaps, vec4(uv, float(sp.shadowIndex), depth - bias));
}

/** Hardware-PCF lookup into a point light's cube in the cube-array shadow map. */
float pointShadow(int slot, vec3 worldPos, vec3 N, vec3 L) {
    vec4 params = lights.pointShadowParams[slot];
    if (params.x < 0.0) return 1.0;

    vec3 lightPos = lights.posRadius[slot].xyz;
    vec3 lightToFrag = worldPos - lightPos;
    float nearPlane = max(params.z, 0.01);
    float farPlane = max(lights.posRadius[slot].w, nearPlane + 0.01);
    // Cube faces store perspective depth along the selected face axis, not the
    // radial distance. Using length() here produced square seams and banding.
    float axisDist = max(max(abs(lightToFrag.x), abs(lightToFrag.y)), abs(lightToFrag.z));
    float depth = farPlane / (farPlane - nearPlane)
                * (1.0 - nearPlane / max(axisDist, nearPlane));

    float bias = params.y + 0.0025 * (1.0 - max(dot(N, L), 0.0));
    // L points from the fragment toward the light; cube directions point away.
    return texture(pointShadowMaps, vec4(-L, params.x), clamp(depth - bias, 0.0, 1.0));
}

vec3 iblIrradiance(vec3 N) {
    return textureLod(irradianceMap, N, 0.0).rgb;
}

vec3 iblPrefiltered(vec3 R, float roughness) {
    return textureLod(prefilteredEnvMap, R, roughness * MAX_REFLECTION_LOD).rgb;
}

#ifndef LIGHTING_NO_VERTEX_LIGHT
/** Cheap directional wrap used for editor gizmos; not used by the main PBR path. */
vec3 lightingVertexLight(vec3 N) {
    vec3 L = normalize(vec3(0.35, 0.85, 0.4));
    return vec3(0.55 + 0.45 * max(dot(normalize(N), L), 0.0));
}
#endif

#ifdef LIGHTING_ENABLE_HEMISPHERE_AMBIENT
vec3 lightingHemisphere(vec3 N, vec3 sky, vec3 ground, float intensity) {
    float t = 0.5 + 0.5 * N.y;
    return mix(ground, sky, t) * max(intensity, 0.0);
}
#endif

#ifdef LIGHTING_ENABLE_FOG
vec3 lightingApplyFog(vec3 color, float distanceToCamera) {
    float start = fog.rangeAndHeight.x;
    float end = max(fog.rangeAndHeight.y, start + 0.001);
    float linear = clamp((distanceToCamera - start) / (end - start), 0.0, 1.0);
    float exp2Fog = 1.0 - exp(-max(fog.colorAndDensity.a, 0.0) * distanceToCamera);
    float factor = max(linear, exp2Fog);
    return mix(color, fog.colorAndDensity.rgb, factor);
}
#endif

/**
 * Shared light accumulation. This is the exact body that shader.frag used before the
 * include refactor; world.frag-equivalent output is unchanged byte-for-byte.
 */
vec3 lightingShade(vec3 worldPos, vec3 N, vec3 V, vec3 albedo,
                   float roughness, float metallic, float ao, vec3 emissive) {
    // Code-facing PBR toggle: simple Lambert diffuse only, no GGX/Fresnel/IBL.
    // Light-family switches live in lights.counts / sun intensity, so this path
    // honours the exact same toggles as the full PBR branch below.
    if (cam.renderFlags.x < 0.5) {
        vec3 diffuse = vec3(0.0);
        int pointN = min(lights.counts.x, 8);
        for (int i = 0; i < pointN; i++) {
            vec3 toLight = lights.posRadius[i].xyz - worldPos;
            float radius = lights.posRadius[i].w;
            float dist = length(toLight);
            if (dist > radius) continue;
            vec3 L = toLight / dist;
            float ratio = dist / radius;
            float window = clamp(1.0 - ratio * ratio * ratio * ratio, 0.0, 1.0);
            vec3 radiance = lights.colorIntensity[i].rgb * lights.colorIntensity[i].w
                          * (window * window) / (dist * dist + 1.0);
            diffuse += albedo * radiance * max(dot(N, L), 0.0) / PI
                     * pointShadow(i, worldPos, N, L);
        }
        int spotN = min(lights.counts.y, 16);
        for (int i = 0; i < spotN; i++) {
            SpotLight sp = spots[i];
            vec3 toLight = sp.position - worldPos;
            float dist = length(toLight);
            if (dist > sp.radius) continue;
            vec3 L = toLight / max(dist, 0.0001);
            float cosAngle = dot(-L, sp.direction);
            if (cosAngle < sp.coneCos) continue;
            float cone = smoothstep(sp.coneCos, sp.coneCos + 0.02, cosAngle);
            float d2 = dist * dist;
            float r2 = sp.radius * sp.radius;
            float window = clamp(1.0 - (d2 * d2) / (r2 * r2), 0.0, 1.0);
            float falloff = (window * window) / (d2 + 1.0);
            // Very narrow cones otherwise amplify radiance and make normal-map
            // highlights sparkle; keep a floor comparable to a wide spot.
            float omega = max(2.0 * PI * (1.0 - sp.coneCos), 0.25);
            vec3 radiance = sp.color * sp.intensity * falloff * cone / omega;
            diffuse += albedo * radiance * max(dot(N, L), 0.0) / PI
                     * spotShadow(worldPos, N, L, sp);
        }
        vec3 sunL = normalize(lights.sunDirIntensity.xyz);
        float sunNdotL = max(dot(N, sunL), 0.0);
        float sunIntensity = max(lights.sunDirIntensity.w, 0.0);
        if (sunNdotL > 0.0 && sunIntensity > 0.0) {
            diffuse += albedo * lights.sunColor.rgb * sunIntensity * sunNdotL / PI
                     * sunShadow(worldPos, N, sunL);
        }
        return diffuse * ao + emissive;
    }

    float NdotV = max(dot(N, V), 0.0);
    vec3 F0 = mix(vec3(0.04), albedo, metallic);

    vec3 Lo = vec3(0.0);
    int count = min(lights.counts.x, 8);
    for (int i = 0; i < count; i++) {
        vec3 toLight = lights.posRadius[i].xyz - worldPos;
        float radius = lights.posRadius[i].w;
        float dist = length(toLight);
        if (dist > radius) continue;
        vec3 L = toLight / dist;
        vec3 H = normalize(V + L);

        float ratio = dist / radius;
        float window = clamp(1.0 - ratio * ratio * ratio * ratio, 0.0, 1.0);
        vec3 radiance = lights.colorIntensity[i].rgb * lights.colorIntensity[i].w
        * (window * window) / (dist * dist + 1.0);

        float NdotL = max(dot(N, L), 0.0);
        float NDF = DistributionGGX(N, H, roughness);
        float G = GeometrySmith(NdotV, NdotL, roughness);
        vec3 F = fresnelSchlick(max(dot(H, V), 0.0), F0);
        vec3 specular = (NDF * G * F) / (4.0 * NdotV * NdotL + 0.0001);
        vec3 kD = (vec3(1.0) - F) * (1.0 - metallic);
        Lo += (kD * albedo / PI + specular) * radiance * NdotL
            * pointShadow(i, worldPos, N, L);
    }

    int spotCount = min(lights.counts.y, 16);
    for (int i = 0; i < spotCount; i++) {
        SpotLight sp = spots[i];
        vec3 toLight = sp.position - worldPos;
        float dist = length(toLight);
        if (dist > sp.radius) continue;
        vec3 L = toLight / max(dist, 0.0001);

        // Cone axis points from the source toward the focus point.
        float cosAngle = dot(-L, sp.direction);
        if (cosAngle < sp.coneCos) continue;
        float cone = smoothstep(sp.coneCos, sp.coneCos + 0.02, cosAngle);

        float d2 = dist * dist;
        float r2 = sp.radius * sp.radius;
        float window = clamp(1.0 - (d2 * d2) / (r2 * r2), 0.0, 1.0);
        float falloff = (window * window) / (d2 + 1.0);
        // Same narrow-cone floor as the simple lighting path.
        float omega = max(2.0 * PI * (1.0 - sp.coneCos), 0.25);
        vec3 radiance = sp.color * sp.intensity * falloff * cone / omega;

        vec3 H = normalize(V + L);
        float NdotL = max(dot(N, L), 0.0);
        float NDF = DistributionGGX(N, H, roughness);
        float G = GeometrySmith(NdotV, NdotL, roughness);
        vec3 F = fresnelSchlick(max(dot(H, V), 0.0), F0);
        vec3 specular = (NDF * G * F) / (4.0 * NdotV * NdotL + 0.0001);
        vec3 kD = (vec3(1.0) - F) * (1.0 - metallic);
        Lo += (kD * albedo / PI + specular) * radiance * NdotL
            * spotShadow(worldPos, N, L, sp);
    }

    // Directional ("sun") light. With no skybox, zero sun intensity leaves only
    // the local point / spot lights visible.
    vec3 sunL = normalize(lights.sunDirIntensity.xyz);
    float sunIntensity = max(lights.sunDirIntensity.w, 0.0);
    float sunNdotL = max(dot(N, sunL), 0.0);
    if (sunNdotL > 0.0 && sunIntensity > 0.0) {
        vec3 H = normalize(V + sunL);
        float NDF = DistributionGGX(N, H, roughness);
        float G = GeometrySmith(NdotV, sunNdotL, roughness);
        vec3 F = fresnelSchlick(max(dot(H, V), 0.0), F0);
        vec3 specular = (NDF * G * F) / (4.0 * NdotV * sunNdotL + 0.0001);
        vec3 kD = (vec3(1.0) - F) * (1.0 - metallic);
        vec3 radiance = lights.sunColor.rgb * sunIntensity;
        Lo += (kD * albedo / PI + specular) * radiance * sunNdotL
            * sunShadow(worldPos, N, sunL);
    }

    // No skybox yet: the empty sky is black, so there is no ambient term.
    // IBL, when explicitly enabled later, replaces this with the baked probe.
    vec3 ambient = vec3(0.0);

    // Full split-sum IBL. The irradiance cube is cosine-convolved, the specular
    // cube is GGX-prefiltered per roughness mip, and brdfLut stores the analytic
    // A/B terms. Disabled by default until a real environment is captured.
    if (lights.iblParams.x > 0.001) {
        vec3 irradiance = iblIrradiance(N);
        vec3 R = reflect(-V, N);
        vec3 prefiltered = iblPrefiltered(R, roughness);
        vec2 envBrdf = texture(brdfLut, vec2(NdotV, roughness)).rg;

        vec3 diffuseIbl = irradiance * albedo * (1.0 - metallic);
        vec3 specularIbl = prefiltered * (F0 * envBrdf.x + envBrdf.y)
                         * lights.iblParams.y;
        ambient = (diffuseIbl + specularIbl) * ao * lights.iblParams.x;
    }

    return ambient + Lo + emissive;
}

#endif // ONESTEP_LIGHTING_GLSL
