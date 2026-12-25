#version 450
#extension GL_GOOGLE_include_directive : require
#include "lighting.glsl"

// Set 1 is a full PBR map set. All images are created as SRGB on the GPU side, so
// linear data maps (normal/roughness/metallic/AO) are re-encoded back to authored
// linear values here. Albedo and emissive are colour maps and stay as-sampled.
layout(set = 1, binding = 0) uniform sampler2D albedoMap;
layout(set = 1, binding = 1) uniform sampler2D normalMap;
layout(set = 1, binding = 2) uniform sampler2D roughnessMap;
layout(set = 1, binding = 3) uniform sampler2D metallicMap;
layout(set = 1, binding = 4) uniform sampler2D aoMap;
layout(set = 1, binding = 5) uniform sampler2D emissiveMap;

layout(push_constant) uniform Draw3DPC {
    mat4 model;
    vec4 material; // roughness, metallic, ao, emissive intensity
    vec4 options;  // x unlit, y textured, z alphaCutoff, w alphaMode (0 opaque,1 cutout,2 blend)
} pc;

layout(location = 0) in vec3 vWorldPos;
layout(location = 1) in vec3 vNormal;
layout(location = 2) in vec2 vUV;
layout(location = 3) in vec4 vColor;

layout(location = 0) out vec4 outColor;

// Data maps are authored as linear bytes but live in an SRGB VkImage; sampling
// decodes them (sRGB->linear). Re-encode to recover the original authored values.
float srgbEncode(float c) {
    return c <= 0.0031308 ? c * 12.92 : 1.055 * pow(c, 1.0 / 2.4) - 0.055;
}
vec3 srgbEncode(vec3 c) {
    return vec3(srgbEncode(c.r), srgbEncode(c.g), srgbEncode(c.b));
}

mat3 cotangentFrame(vec3 N, vec3 p, vec2 uv) {
    vec3 dp1 = dFdx(p);
    vec3 dp2 = dFdy(p);
    vec2 duv1 = dFdx(uv);
    vec2 duv2 = dFdy(uv);

    vec3 dp2perp = cross(dp2, N);
    vec3 dp1perp = cross(N, dp1);
    vec3 T = dp2perp * duv1.x + dp1perp * duv2.x;
    vec3 B = dp2perp * duv1.y + dp1perp * duv2.y;

    float invmax = inversesqrt(max(dot(T, T), dot(B, B)));
    if (invmax <= 0.0 || isnan(invmax) || isinf(invmax)) {
        // Fallback orthonormal basis when derivatives are degenerate.
        vec3 up = abs(N.z) < 0.999 ? vec3(0.0, 0.0, 1.0) : vec3(0.0, 1.0, 0.0);
        T = normalize(cross(up, N));
        B = cross(N, T);
        return mat3(T, B, N);
    }
    return mat3(T * invmax, B * invmax, N);
}

void main() {
    vec3 N = normalize(vNormal);
    bool textured = pc.options.y > 0.5;
    vec4 albedoTex = textured ? texture(albedoMap, vUV) : vec4(1.0);
    vec4 base = vColor * albedoTex;

    int alphaMode = int(pc.options.w + 0.5);
    if (alphaMode == 1 && base.a < pc.options.z) discard;
    if (alphaMode == 0) base.a = 1.0;

    // options.x != 0 selects unlit vertex-colour output.
    if (pc.options.x > 0.5) {
        outColor = base;
        return;
    }

    float roughness = clamp(pc.material.x, 0.04, 1.0);
    float metallic = clamp(pc.material.y, 0.0, 1.0);
    float ao = clamp(pc.material.z, 0.0, 8.0);
    vec3 emissive = base.rgb * max(pc.material.w, 0.0);

    if (textured) {
        vec3 nSample = srgbEncode(texture(normalMap, vUV).xyz) * 2.0 - 1.0;
        if (dot(nSample, nSample) > 1e-6) {
            N = normalize(cotangentFrame(N, vWorldPos, vUV) * nSample);
        }
        // Data maps were authored as linear but uploaded through an SRGB image format.
        roughness *= clamp(srgbEncode(texture(roughnessMap, vUV).g), 0.04, 1.0);
        metallic *= clamp(srgbEncode(texture(metallicMap, vUV).b), 0.0, 1.0);
        ao *= clamp(srgbEncode(texture(aoMap, vUV).r), 0.0, 1.0);
        vec4 e = texture(emissiveMap, vUV);
        emissive += e.rgb * max(pc.material.w, 0.0);
    }

    vec3 V = normalize(cam.camPos.xyz - vWorldPos);
    vec3 shaded = lightingShade(vWorldPos, N, V, base.rgb, roughness, metallic, ao, emissive);
    outColor = vec4(shaded, base.a);
}
