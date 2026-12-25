#version 450
layout(location = 0) in vec2 vUV;
layout(set = 0, binding = 0) uniform sampler2D hdrTex;
layout(set = 0, binding = 1) uniform sampler2D bloomTex;
layout(set = 0, binding = 2) uniform sampler2D volumetricTex;

// Optional CryoTheatre-derived geometry inputs. They are always bound to a valid
// image; the push-constant flags decide whether they are read.
layout(set = 0, binding = 3) uniform sampler2D ssaoTex;
layout(set = 0, binding = 4) uniform sampler2D velocityTex;
layout(set = 0, binding = 5) uniform sampler2D depthTex;
layout(set = 0, binding = 6) uniform sampler2D tileMaxTex;
layout(set = 0, binding = 7) uniform sampler2D reconstructedVelocityTex;

// Camera history for geometry that is absent from the explicit velocity target
// (Draw3D solids, chunks and sprites). Both matrices are unjittered.
layout(set = 0, binding = 8) uniform CameraVelocityUBO {
    mat4 invViewProj;
    mat4 prevViewProj;
    vec4 screenParams;
} camVel;

layout(push_constant) uniform PC {
    float bloomIntensity;
    float volumetricStrength;
    float motionEnabled;
    float motionStrength;
    float ssaoMix;
    float maxBlurRadius;
    float minVelocity;
    float nearPlane;
    float farPlane;
    float pad0;
    float pad1;
    float pad2;
} pc;

layout(location = 0) out vec4 outColor;

const float EXPOSURE = 1.0;
const int MAX_MOTION_SAMPLES = 12;

// AgX default contrast curve (6th-degree polynomial approximation)
vec3 agxContrast(vec3 x) {
    vec3 x2 = x * x;
    vec3 x4 = x2 * x2;
    return  15.5    * x4 * x2
    - 40.14   * x4 * x
    + 31.96   * x4
    - 6.868   * x2 * x
    + 0.4298  * x2
    + 0.1191  * x
    - 0.00232;
}

vec3 agx_tonemap(vec3 color) {
    const mat3 agx_mat = mat3(
            0.842479062253094, 0.0423282422610123, 0.0423756549057051,
            0.0784335999999992, 0.875459670000005, 0.0784336,
            0.0792237451477643, 0.0791661274605434, 0.879142971193781
    );
    const mat3 agx_mat_inv = mat3(
            1.19687900512017, -0.0528968532388903, -0.0529716355144402,
            -0.0980208811401368, 1.15190312990417, -0.0980434501171241,
            -0.0990297440797205, -0.0989611768214418, 1.15107367264116
    );
    const float minEv = -12.47393;
    const float maxEv = 4.026069;

    color = agx_mat * color;
    color = max(color, vec3(1e-10));
    color = log2(color);
    color = clamp((color - minEv) / (maxEv - minEv), 0.0, 1.0);
    color = agxContrast(color);
    color = agx_mat_inv * color;
    color = pow(max(color, vec3(0.0)), vec3(2.2));
    return clamp(color, 0.0, 1.0);
}

float linearizeDepth(float d) {
    // Vulkan ZO projection: z_ndc = d, not the OpenGL [-1,1] range.
    return (pc.nearPlane * pc.farPlane)
            / max(pc.farPlane - d * (pc.farPlane - pc.nearPlane), 1.0e-6);
}

// Reprojects a depth sample through the current/previous camera pair. This is
// camera-motion only (static objects), but unlike the GpuModel velocity target it
// covers every opaque pixel that wrote depth in the HDR pass.
vec2 cameraVelocity(vec2 uv, float depth) {
    if (depth >= 0.9999) return vec2(0.0);
    vec2 ndc = uv * 2.0 - 1.0;
    vec4 world = camVel.invViewProj * vec4(ndc, depth, 1.0);
    if (abs(world.w) < 1.0e-6) return vec2(0.0);
    world /= world.w;
    vec4 prevClip = camVel.prevViewProj * world;
    if (prevClip.w < 1.0e-6) return vec2(0.0);
    vec2 prevNdc = prevClip.xy / prevClip.w;
    return (ndc - prevNdc) * 0.5 * camVel.screenParams.xy;
}

vec3 motionBlur(vec3 centerColor, vec2 uv, vec2 screenSize) {
    if (pc.motionEnabled < 0.5) return centerColor;

    float centerDepth = texture(depthTex, uv).r;
    if (centerDepth >= 0.9999) return centerColor;

    vec2 velocity = texture(velocityTex, uv).xy;
    if (dot(velocity, velocity) < 1.0e-6) velocity = cameraVelocity(uv, centerDepth);
    float speed = length(velocity);
    if (speed < pc.minVelocity) return centerColor;

    vec2 direction = velocity / speed;
    vec2 texel = 1.0 / screenSize;

    vec2 tileCount = ceil(screenSize / 16.0);
    ivec2 tileCoord = ivec2(uv * screenSize / 16.0);
    vec2 tileMax = texture(tileMaxTex, (vec2(tileCoord) + 0.5) / tileCount).xy;
    float adaptive = clamp(length(tileMax) / (screenSize.x * 0.5), 0.0, 1.0);
    int samples = clamp(int(float(MAX_MOTION_SAMPLES) * adaptive), 2, MAX_MOTION_SAMPLES);

    float radius = min(speed * pc.motionStrength, pc.maxBlurRadius);
    float centerLinear = linearizeDepth(centerDepth);

    vec3 accum = centerColor;
    float total = 1.0;

    for (int pass = 0; pass < 2; pass++) {
        float sign = pass == 0 ? 1.0 : -1.0;
        for (int i = 1; i < MAX_MOTION_SAMPLES; i++) {
            if (i >= samples) break;
            float offset = float(i) / float(samples - 1);
            vec2 sampleUV = clamp(uv + direction * sign * offset * radius * texel,
                                  vec2(0.001), vec2(0.999));

            float sampleDepth = texture(depthTex, sampleUV).r;
            float sampleLinear = linearizeDepth(sampleDepth);
            float depthDiff = abs(centerLinear - sampleLinear);
            float depthWeight = 1.0;
            if (depthDiff > centerLinear * 0.05) {
                depthWeight = sampleLinear > centerLinear ? 0.1 : exp(-depthDiff * 10.0);
            }

            vec2 sampleVel = texture(velocityTex, sampleUV).xy;
            if (dot(sampleVel, sampleVel) < 1.0e-6) {
                sampleVel = cameraVelocity(sampleUV, sampleDepth);
            }
            float velocityWeight = 1.0 / (1.0 + length(velocity - sampleVel) * 0.1);
            float weight = depthWeight * velocityWeight;
            accum += texture(hdrTex, sampleUV).rgb * weight;
            total += weight;
        }
    }
    return accum / total;
}

void main() {
    vec2 screenSize = vec2(textureSize(hdrTex, 0));
    vec3 hdr = texture(hdrTex, vUV).rgb;

    if (pc.motionEnabled > 0.5) {
        hdr = motionBlur(hdr, vUV, screenSize);
    }
    if (pc.ssaoMix > 0.0) {
        float ao = texture(ssaoTex, vUV).r;
        hdr *= mix(1.0, ao, pc.ssaoMix);
    }

    vec3 bloom = texture(bloomTex, vUV).rgb;
    vec3 volumetric = texture(volumetricTex, vUV).rgb;
    vec3 color = (hdr + bloom * pc.bloomIntensity + volumetric * pc.volumetricStrength) * EXPOSURE;
    outColor = vec4(agx_tonemap(color), 1.0);
}
