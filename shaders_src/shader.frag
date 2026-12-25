#version 450
#extension GL_GOOGLE_include_directive : require
#include "lighting.glsl"

layout(location = 0) in vec3 vWorldPos;
layout(location = 1) in vec2 vUV;
layout(location = 2) in vec3 vNormal;
layout(location = 3) in vec3 vTangent;
layout(location = 4) flat in int vMaterialIndex;

struct Material {
    int albedoIndex; int normalIndex; int roughnessIndex; int metallicIndex;
    int aoIndex; int emissiveIndex; int alphaMode; int alphaCutoffBits;
    vec4 albedoFactor;
    float roughnessFactor; float metallicFactor; float aoFactor; float emissiveStrength;
};

layout(set = 0, binding = 2) readonly buffer MaterialBuffer { Material materials[]; };

layout(set = 0, binding = 3) uniform sampler2D albedoAtlas;
layout(set = 0, binding = 4) uniform sampler2D normalAtlas;
layout(set = 0, binding = 5) uniform sampler2D roughnessAtlas;
layout(set = 0, binding = 6) uniform sampler2D metallicAtlas;
layout(set = 0, binding = 7) uniform sampler2D aoAtlas;

layout(push_constant) uniform PC {
    int instanceBase;
    int forceAlpha;
} pc;

layout(location = 0) out vec4 outColor;

vec2 atlasUV(int tileIndex, vec2 localUV) {
    // Tile 0 is a neutral texture of the right kind; never sample raw 0..1 UVs
    // across the whole atlas when a material has no texture.
    int tile = max(tileIndex, 0);
    int tx = tile % cam.tilesPerRow;
    int ty = tile / cam.tilesPerRow;
    float scale = 1.0 / float(cam.tilesPerRow);
    return (vec2(tx, ty) + localUV) * scale;
}

void main() {
    Material mat = materials[clamp(vMaterialIndex, 0, MAX_MATERIALS - 1)];

    vec4 albedoTexel = texture(albedoAtlas, atlasUV(mat.albedoIndex, vUV));
    float alpha = albedoTexel.a * mat.albedoFactor.a;
    float alphaCutoff = uintBitsToFloat(uint(mat.alphaCutoffBits));
    // 0 opaque, 1 cutout, 2 blend. Cutout keeps depth writes and shadow-compatible
    // silhouettes; blend is rendered in the sorted transparent pass.
    if (mat.alphaMode == 1 && alpha < alphaCutoff) discard;

    vec3 albedo = albedoTexel.rgb * mat.albedoFactor.rgb;
    float roughness = clamp(texture(roughnessAtlas, atlasUV(mat.roughnessIndex, vUV)).r * mat.roughnessFactor, 0.04, 1.0);
    float metallic = clamp(texture(metallicAtlas, atlasUV(mat.metallicIndex, vUV)).r * mat.metallicFactor, 0.0, 1.0);
    float ao = texture(aoAtlas, atlasUV(mat.aoIndex, vUV)).r * mat.aoFactor;

    vec3 N = normalize(vNormal);
    if (mat.normalIndex >= 0) {
        // Rebuild the tangent frame from screen-space derivatives. This preserves
        // handedness on mirrored UV islands; a fixed B = cross(N, T) flips part of
        // a mesh and makes point/spot lighting stop at a hard seam.
        vec3 dp1 = dFdx(vWorldPos);
        vec3 dp2 = dFdy(vWorldPos);
        vec2 duv1 = dFdx(vUV);
        vec2 duv2 = dFdy(vUV);
        vec3 T = dp1 * duv2.y - dp2 * duv1.y;
        vec3 B = -dp1 * duv2.x + dp2 * duv1.x;
        if (dot(T, T) < 1e-10 || dot(B, B) < 1e-10) {
            // Degenerate UVs: fall back to the imported tangent and a fixed basis.
            T = vTangent - N * dot(N, vTangent);
            if (dot(T, T) < 1e-6) {
                vec3 up = abs(N.y) < 0.999 ? vec3(0.0, 1.0, 0.0) : vec3(1.0, 0.0, 0.0);
                T = cross(up, N);
            }
            T = normalize(T);
            B = cross(N, T);
        } else {
            T = normalize(T);
            B = normalize(B);
        }
        vec3 n = texture(normalAtlas, atlasUV(mat.normalIndex, vUV)).rgb * 2.0 - 1.0;
        N = normalize(mat3(T, B, N) * n);
    }

    vec3 V = normalize(cam.camPos.xyz - vWorldPos);
    // Additive emissive term for imported materials that explicitly opt in.
    vec3 emissive = albedo * mat.emissiveStrength;
    vec3 shaded = lightingShade(vWorldPos, N, V, albedo, roughness, metallic, ao, emissive);

    // Billboards always composite their texture alpha; regular models only do so
    // when the material was imported as ALPHA_BLEND (or auto-detected as such).
    float outAlpha = (mat.alphaMode == 2 || pc.forceAlpha != 0) ? alpha : 1.0;
    outColor = vec4(shaded, outAlpha); // linear HDR, tonemapped in composite
}
