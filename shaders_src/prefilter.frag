#version 450

layout(location = 0) in vec2 vUV;
layout(location = 0) out vec4 outColor;

layout(set = 0, binding = 0) uniform samplerCube environmentMap;

// params.x = cube face, params.y = roughness, params.z = target mip level.
layout(push_constant) uniform PC {
    vec4 params;
} pc;

const float PI = 3.14159265359;

float radicalInverseVdc(uint bits) {
    bits = (bits << 16u) | (bits >> 16u);
    bits = ((bits & 0x55555555u) << 1u) | ((bits & 0xAAAAAAAAu) >> 1u);
    bits = ((bits & 0x33333333u) << 2u) | ((bits & 0xCCCCCCCCu) >> 2u);
    bits = ((bits & 0x0F0F0F0Fu) << 4u) | ((bits & 0xF0F0F0F0u) >> 4u);
    bits = ((bits & 0x00FF00FFu) << 8u) | ((bits & 0xFF00FF00u) >> 8u);
    return float(bits) * 2.404825557695773e-9;
}

vec2 hammersley(uint i, uint count) {
    return vec2(float(i) / float(count), radicalInverseVdc(i));
}

vec3 cubeDirection(vec2 uv, int face) {
    vec2 s = uv * 2.0 - 1.0;
    switch (face) {
        case 0:  return normalize(vec3( 1.0, -s.y, -s.x));
        case 1:  return normalize(vec3(-1.0, -s.y,  s.x));
        case 2:  return normalize(vec3( s.x,  1.0,  s.y));
        case 3:  return normalize(vec3( s.x, -1.0, -s.y));
        case 4:  return normalize(vec3( s.x, -s.y,  1.0));
        default: return normalize(vec3(-s.x, -s.y, -1.0));
    }
}

vec3 importanceSampleGGX(vec2 xi, vec3 N, float roughness) {
    float a = roughness * roughness;

    float phi = 2.0 * PI * xi.x;
    float cosTheta = sqrt((1.0 - xi.y) / max(1.0 + (a * a - 1.0) * xi.y, 1e-6));
    float sinTheta = sqrt(max(0.0, 1.0 - cosTheta * cosTheta));

    vec3 h = vec3(cos(phi) * sinTheta, sin(phi) * sinTheta, cosTheta);

    vec3 up = abs(N.z) < 0.999 ? vec3(0.0, 0.0, 1.0) : vec3(1.0, 0.0, 0.0);
    vec3 tangent = normalize(cross(up, N));
    vec3 bitangent = cross(N, tangent);
    return normalize(tangent * h.x + bitangent * h.y + N * h.z);
}

void main() {
    int face = int(pc.params.x + 0.5);
    float roughness = clamp(pc.params.y, 0.04, 1.0);

    vec3 N = cubeDirection(vUV, face);
    vec3 V = N;

    const uint SAMPLE_COUNT = 128u;
    vec3 prefiltered = vec3(0.0);
    float totalWeight = 0.0;

    for (uint i = 0u; i < SAMPLE_COUNT; ++i) {
        vec2 xi = hammersley(i, SAMPLE_COUNT);
        vec3 H = importanceSampleGGX(xi, N, roughness);
        vec3 L = normalize(2.0 * dot(V, H) * H - V);

        float NdotL = max(dot(N, L), 0.0);
        if (NdotL > 0.0) {
            prefiltered += textureLod(environmentMap, L, 0.0).rgb * NdotL;
            totalWeight += NdotL;
        }
    }

    outColor = vec4(prefiltered / max(totalWeight, 1e-4), 1.0);
}
