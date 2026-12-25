#version 450

struct Material {
    ivec4 facesA;       // faces 0..3: +X, -X, +Y, -Y
    ivec2 facesB;       // faces 4..5: +Z, -Z
    uint roughnessBits; // std430-compatible float bits
    uint flags;         // bit0 nearest, bit1 sRGB (per-type fallback)
    vec4 params;        // roughness, nearest, srgb, reserved
};

layout(set = 0, binding = 0) uniform CameraUBO {
    mat4 view;
    mat4 proj;
    vec4 camPos;
} cam;

layout(set = 0, binding = 1) readonly buffer Materials {
    Material materials[];
};

layout(set = 0, binding = 2) uniform sampler2DArray albedoArray;
layout(set = 0, binding = 3) uniform sampler2DArray normalArray;
layout(set = 0, binding = 4) uniform sampler2DArray roughnessArray;

layout(location = 0) in vec2 vUv;
layout(location = 1) in vec4 vColor;
layout(location = 2) in vec3 vNormal;
layout(location = 3) flat in ivec4 vTex;

layout(location = 0) out vec4 outColor;

vec4 sampleLayer(sampler2DArray tex, vec2 uv, int layer, bool nearest) {
    if (nearest) {
        ivec2 dim = textureSize(tex, 0).xy;
        vec2 wrapped = fract(uv);
        ivec2 xy = clamp(ivec2(floor(wrapped * vec2(dim))), ivec2(0), dim - 1);
        return texelFetch(tex, ivec3(xy, layer), 0);
    }
    return texture(tex, vec3(uv, float(layer)));
}

void main() {
    int material = max(vTex.y, 0);
    bool nearest = (vTex.z & 1) != 0;
    bool srgb = (vTex.z & 2) != 0;
    bool remapped = (vTex.z & 4) != 0;

    Material mat = materials[material];
    int face = clamp(vTex.w, 0, 5);
    int tableLayer = face < 4 ? mat.facesA[face] : (face == 4 ? mat.facesB.x : mat.facesB.y);
    // Face remaps are per placement, so their layer comes from the vertex; ordinary
    // faces use the per-type material table in the SSBO.
    int layer = max(remapped ? vTex.x : tableLayer, 0);

    vec4 texel = sampleLayer(albedoArray, vUv, layer, nearest);
    if (texel.a < 0.01) discard;
    if (srgb) texel.rgb = pow(texel.rgb, vec3(2.2));

    vec3 tangentNormal = sampleLayer(normalArray, vUv, layer, nearest).xyz * 2.0 - 1.0;
    vec3 n = normalize(vNormal + tangentNormal * 0.2);
    float roughTexel = sampleLayer(roughnessArray, vUv, layer, nearest).r;
    float roughness = clamp(uintBitsToFloat(mat.roughnessBits), 0.04, 1.0);
    roughness = clamp(roughness * mix(0.75, 1.25, roughTexel), 0.04, 1.0);

    vec3 lightDir = normalize(vec3(0.35, 0.85, 0.4));
    float diffuse = max(dot(n, lightDir), 0.0);
    vec3 halfDir = normalize(lightDir + vec3(0.0, 1.0, 0.0));
    float specPower = mix(96.0, 4.0, roughness);
    float spec = pow(max(dot(n, halfDir), 0.0), specPower) * 0.12 * (1.0 - roughness);
    float light = 0.55 + 0.45 * diffuse;

    // Vertex alpha carries the baked per-corner AO/light factor for this milestone.
    // FLAT meshes write 1.0 here, which preserves the M3a output exactly.
    float lightFactor = clamp(vColor.a, 0.0, 1.0);
    outColor = vec4(texel.rgb * vColor.rgb * light * lightFactor + spec * lightFactor, texel.a);
}
