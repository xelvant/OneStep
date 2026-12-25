#version 450
#extension GL_GOOGLE_include_directive : require
#include "lighting.glsl"

// Frosted-glass surface for deferred Draw3D faces.
// set 1 binding 0: RG = fine refraction normal, B = frost weight, A = coverage.
// set 2 binding 0: snapshot of the opaque HDR scene, copied before this pass so the
// glass never samples the image currently bound as its colour attachment.
layout(set = 1, binding = 0) uniform sampler2D faceTexture;
layout(set = 2, binding = 0) uniform sampler2D sceneColor;

layout(push_constant) uniform Draw3DPC {
    mat4 model;
    vec4 material;  // x roughness, y metallic, z ao, w emissive
    vec4 options;   // x unlit, y textured, z refraction UV radius, w frost UV radius
} pc;

layout(location = 0) in vec3 vWorldPos;
layout(location = 1) in vec3 vNormal;
layout(location = 2) in vec2 vUV;
layout(location = 3) in vec4 vColor;

layout(location = 0) out vec4 outColor;

vec3 frostNormal(vec3 N, vec2 encoded) {
    vec2 xy = clamp(encoded * 2.0 - 1.0, vec2(-0.95), vec2(0.95));
    float z = sqrt(max(0.02, 1.0 - dot(xy, xy)));

    vec3 dp1 = dFdx(vWorldPos);
    vec3 dp2 = dFdy(vWorldPos);
    vec2 duv1 = dFdx(vUV);
    vec2 duv2 = dFdy(vUV);
    vec3 T = dp1 * duv2.y - dp2 * duv1.y;
    vec3 B = dp2 * duv1.x - dp1 * duv2.x;
    float inv = inversesqrt(max(max(dot(T, T), dot(B, B)), 0.000001));
    T *= inv;
    B *= inv;
    return normalize(T * xy.x + B * xy.y + N * z);
}

vec3 sceneAt(vec2 uv) {
    return texture(sceneColor, clamp(uv, vec2(0.002), vec2(0.998))).rgb;
}

void main() {
    vec3 N = normalize(vNormal);
    if (pc.options.x > 0.5) {
        outColor = vColor;
        return;
    }

    vec4 frost = texture(faceTexture, vUV);
    vec3 perturbed = frostNormal(N, frost.rg);
    vec3 V = normalize(cam.camPos.xyz - vWorldPos);

    // The projection is the exact one used to rasterise this fragment, so this is
    // the same screen UV the snapshot was written to (Vulkan's Y flip included).
    vec4 clip = cam.proj * cam.view * vec4(vWorldPos, 1.0);
    vec2 screenUV = clip.xy / max(abs(clip.w), 0.0001) * 0.5 + 0.5;

    // Frost bends the view ray through the fine normal, then spreads the tap across
    // a small neighbourhood so point-light highlights and wallpaper detail blur.
    vec2 bend = (perturbed.xy - N.xy) * pc.options.z;
    vec2 uv = screenUV + bend;
    float blur = pc.options.w * (0.45 + frost.b);
    vec3 behind = sceneAt(uv) * 0.28;
    behind += sceneAt(uv + vec2( blur, 0.0)) * 0.18;
    behind += sceneAt(uv + vec2(-blur, 0.0)) * 0.18;
    behind += sceneAt(uv + vec2(0.0,  blur)) * 0.18;
    behind += sceneAt(uv + vec2(0.0, -blur)) * 0.18;

    float fresnel = pow(1.0 - max(dot(perturbed, V), 0.0), 5.0);
    vec3 R = reflect(-V, perturbed);
    vec4 reflectedClip = cam.proj * cam.view * vec4(vWorldPos + R * 1.5, 1.0);
    vec3 reflected = behind;
    if (reflectedClip.w > 0.0) {
        vec2 reflectedUV = reflectedClip.xy / reflectedClip.w * 0.5 + 0.5;
        reflected = sceneAt(reflectedUV);
    }

    float roughness = clamp(mix(0.06, pc.material.x, frost.b), 0.03, 0.65);
    vec3 lit = lightingShade(vWorldPos, perturbed, V, vColor.rgb * 0.18,
            roughness, 0.0, pc.material.z, vec3(0.0));
    vec3 color = mix(behind, reflected, fresnel * 0.35)
            + lit * (0.85 + 0.75 * fresnel)
            + vColor.rgb * 0.035;
    float alpha = clamp(vColor.a * (0.62 + 0.22 * fresnel + 0.12 * frost.a), 0.0, 1.0);
    outColor = vec4(color, alpha);
}
