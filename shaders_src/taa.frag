// TAA.FRAG
// Velocity-aware temporal resolve with catmull-rom neighborhood clamping and
// contrast-adaptive sharpening. Runs in HDR (pre-tonemap).
#version 450

layout(set = 0, binding = 0) uniform sampler2D currentColor;
layout(set = 0, binding = 1) uniform sampler2D velocityTex;
layout(set = 0, binding = 2) uniform sampler2D historyTex;

layout(push_constant) uniform PC {
    vec2 texelSize;   // 1.0 / viewport size
    vec2 jitter;      // current frame jitter in pixels
    vec4 params;      // blend, sharpen, sharpenClamp, pad
} pc;

layout(location = 0) in vec2 vUV;
layout(location = 0) out vec4 outColor;
layout(location = 1) out vec4 outHistory;

float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

void main() {
    vec2 uv = vUV;

    vec2 velocity = texture(velocityTex, uv).xy; // pixels
    vec2 jitterPx = pc.jitter;

    // Adding to m02/m12 shifts content by -jitter pixels (left for X, up for Y
    // with Vulkan's y-down viewport). Sample the current image at the same offset
    // to put it back on the unjittered output grid.
    vec2 currentUv = uv - jitterPx * pc.texelSize;
    // history is the previous frame's resolved (unjittered) image; just reproject by motion.
    vec2 historyUv = uv - velocity * pc.texelSize;

    vec3 current = texture(currentColor, currentUv).rgb;

    // 3x3 neighborhood of the current sample for clamping the history
    vec3 n[9];
    n[0] = texture(currentColor, currentUv + vec2(-1.0, -1.0) * pc.texelSize).rgb;
    n[1] = texture(currentColor, currentUv + vec2( 0.0, -1.0) * pc.texelSize).rgb;
    n[2] = texture(currentColor, currentUv + vec2( 1.0, -1.0) * pc.texelSize).rgb;
    n[3] = texture(currentColor, currentUv + vec2(-1.0,  0.0) * pc.texelSize).rgb;
    n[4] = current;
    n[5] = texture(currentColor, currentUv + vec2( 1.0,  0.0) * pc.texelSize).rgb;
    n[6] = texture(currentColor, currentUv + vec2(-1.0,  1.0) * pc.texelSize).rgb;
    n[7] = texture(currentColor, currentUv + vec2( 0.0,  1.0) * pc.texelSize).rgb;
    n[8] = texture(currentColor, currentUv + vec2( 1.0,  1.0) * pc.texelSize).rgb;

    // color AABB from the neighborhood (per-channel min/max, no luminance weight for simplicity)
    vec3 minCol = n[0], maxCol = n[0];
    for (int i = 1; i < 9; i++) {
        minCol = min(minCol, n[i]);
        maxCol = max(maxCol, n[i]);
    }

    vec4 historySample = texture(historyTex, historyUv);
    vec3 history = historySample.rgb;
    vec3 clampedHistory = clamp(history, minCol, maxCol);

    // velocity disocclusion: if velocity is huge, trust the current frame
    float velLen = length(velocity);
    float disocclusion = smoothstep(12.0, 40.0, velLen);

    // pc.params.x is the HISTORY weight (RenderSettings.taaBlend = 0.9 means
    // 90% history). The old mix arguments inverted it and only kept 10% history.
    float historyWeight = mix(pc.params.x, 0.0, disocclusion);
    // history alpha == 0 means this bank was never written yet (first frames) — use current fully
    historyWeight = mix(historyWeight, 0.0, 1.0 - step(0.5, historySample.a));
    vec3 resolved = mix(current, clampedHistory, historyWeight);

    // contrast-adaptive sharpening (neon-style)
    vec3 avg = (n[1] + n[3] + n[5] + n[7]) * 0.25;
    vec3 highPass = resolved - avg;
    vec3 sharp = resolved + highPass * pc.params.y;

    // only sharpen edges, not noise: weight by contrast of the neighborhood
    float neighborLuma = luma(avg);
    float centerLuma = luma(resolved);
    float contrast = abs(centerLuma - neighborLuma);
    float amount = clamp(contrast * pc.params.z, 0.0, 1.0);

    outColor = vec4(mix(resolved, sharp, amount), 1.0);
    outHistory = outColor;
}
