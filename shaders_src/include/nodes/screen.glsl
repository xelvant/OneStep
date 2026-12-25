#ifndef ONESTEP_NODES_SCREEN_GLSL
#define ONESTEP_NODES_SCREEN_GLSL

// M5 node library: depth, screen-space and post-processing helpers.
// Functions that rely on gl_FragCoord are fragment-stage only.
// nodesFilmGrain / nodesGlitch call nodesHash11 from nodes/noise.glsl directly;
// callers of those two functions must include noise.glsl as well.
// nodesDepthToWorldGlobal / nodesReconstructNormalGlobal expect globals.glsl to
// expose frameUniforms.invViewProj (a mat4).

float nodesDepthFade(float dist, float start, float end) {
    float a = max(start, 0.0);
    float b = max(end, a + 1e-3);
    return 1.0 - smoothstep(a, b, dist);
}

float nodesSoftParticle(float depthDiff, float thickness) {
    return clamp(depthDiff / max(thickness, 1e-4), 0.0, 1.0);
}

vec2 nodesRefraction(vec2 uv, vec3 N, float strength) {
    vec3 n = normalize(N);
    return clamp(uv + n.xy * max(strength, 0.0), vec2(0.0), vec2(1.0));
}

vec4 nodesRefractionSample(sampler2D scene, vec2 uv, vec3 N, float strength) {
    return texture(scene, nodesRefraction(uv, N, strength));
}

vec3 nodesChromaticRefraction(sampler2D scene, vec2 uv, vec3 N, float strength) {
    vec2 o = nodesRefraction(vec2(0.0), N, strength);
    vec2 base = clamp(uv, vec2(0.0), vec2(1.0));
    float r = texture(scene, clamp(base + o, vec2(0.0), vec2(1.0))).r;
    float g = texture(scene, base).g;
    float b = texture(scene, clamp(base - o, vec2(0.0), vec2(1.0))).b;
    return vec3(r, g, b);
}

vec3 nodesUnderwaterTint(float depth, vec3 tintColor) {
    float f = 1.0 - exp(-max(depth, 0.0) * 0.12);
    return max(tintColor, vec3(0.0)) * f;
}

vec3 nodesUnderwaterTintColor(vec3 color, float depth, vec3 tintColor) {
    float f = 1.0 - exp(-max(depth, 0.0) * 0.12);
    return mix(max(color, vec3(0.0)), max(tintColor, vec3(0.0)), clamp(f, 0.0, 1.0));
}

vec4 nodesScreenOutline(sampler2D scene, sampler2D depth, vec2 uv, float thickness, vec3 color) {
    vec2 texel = thickness / max(vec2(textureSize(scene, 0)), vec2(1.0));
    float dc = texture(depth, uv).r;
    float e = 0.0;
    e = max(e, abs(dc - texture(depth, uv + vec2(texel.x, 0.0)).r));
    e = max(e, abs(dc - texture(depth, uv - vec2(texel.x, 0.0)).r));
    e = max(e, abs(dc - texture(depth, uv + vec2(0.0, texel.y)).r));
    e = max(e, abs(dc - texture(depth, uv - vec2(0.0, texel.y)).r));
    float edge = smoothstep(0.002, 0.01, e);
    return vec4(mix(texture(scene, uv).rgb, max(color, vec3(0.0)), edge), 1.0);
}

vec4 nodesScreenOutlineScreen(sampler2D scene, sampler2D depth, float thickness, vec3 color) {
    vec2 uv = gl_FragCoord.xy / max(vec2(textureSize(scene, 0)), vec2(1.0));
    return nodesScreenOutline(scene, depth, uv, thickness, color);
}

float nodesEdgeDetectUv(sampler2D scene, vec2 uv, float thickness) {
    vec2 size = max(vec2(textureSize(scene, 0)), vec2(1.0));
    vec2 texel = thickness / size;
    vec3 c = texture(scene, uv).rgb;
    float e = 0.0;
    e += distance(c, texture(scene, uv + vec2(texel.x, 0.0)).rgb);
    e += distance(c, texture(scene, uv - vec2(texel.x, 0.0)).rgb);
    e += distance(c, texture(scene, uv + vec2(0.0, texel.y)).rgb);
    e += distance(c, texture(scene, uv - vec2(0.0, texel.y)).rgb);
    return smoothstep(0.05, 0.35, e * 0.25);
}

float nodesEdgeDetect(sampler2D scene, float thickness) {
    vec2 uv = gl_FragCoord.xy / max(vec2(textureSize(scene, 0)), vec2(1.0));
    return nodesEdgeDetectUv(scene, uv, thickness);
}

vec4 nodesBlur(sampler2D scene, float radius, int samples) {
    vec2 size = max(vec2(textureSize(scene, 0)), vec2(1.0));
    vec2 uv = gl_FragCoord.xy / size;
    int n = clamp(samples, 2, 8); // <= 16 total taps (8 per axis)
    vec4 sum = texture(scene, uv);
    float weight = 1.0;
    vec2 stepUv = radius / size;
    for (int i = 1; i < 8; ++i) {
        if (i >= n) break;
        float w = 1.0 - float(i) / float(n);
        vec2 o = stepUv * float(i);
        sum += (texture(scene, uv + vec2(o.x, 0.0)) + texture(scene, uv - vec2(o.x, 0.0))
              + texture(scene, uv + vec2(0.0, o.y)) + texture(scene, uv - vec2(0.0, o.y))) * w;
        weight += 4.0 * w;
    }
    return sum / max(weight, 1e-5);
}

vec3 nodesBloomMask(vec3 color, float threshold, float knee) {
    vec3 c = max(color, vec3(0.0));
    float l = dot(c, vec3(0.2126, 0.7152, 0.0722));
    float t = max(threshold, 0.0);
    float k = max(knee, 1e-3);
    float soft = clamp(l - t + k, 0.0, 2.0 * k);
    soft = soft * soft / (4.0 * k);
    float contribution = max(soft, l - t) / max(l, 1e-4);
    return c * contribution;
}

float nodesVignette(vec2 uv, float f) {
    vec2 p = (clamp(uv, 0.0, 1.0) - 0.5) * 2.0;
    float r = dot(p, p);
    return 1.0 - smoothstep(0.25, 1.5, r) * clamp(f, 0.0, 1.0);
}

vec2 nodesChromaticOffset(vec2 uv, float strength) {
    return (clamp(uv, 0.0, 1.0) - 0.5) * 2.0 * max(strength, 0.0) * 0.02;
}

vec3 nodesChromaticAberration(sampler2D scene, vec2 uv, float strength) {
    vec2 d = nodesChromaticOffset(uv, strength);
    float r = texture(scene, clamp(uv + d, vec2(0.0), vec2(1.0))).r;
    float g = texture(scene, uv).g;
    float b = texture(scene, clamp(uv - d, vec2(0.0), vec2(1.0))).b;
    return vec3(r, g, b);
}

float nodesFilmGrain(vec2 uv, float time) {
    return nodesHash11(dot(uv, vec2(127.1, 311.7)) + time * 37.0) - 0.5;
}

vec2 nodesCrt(vec2 uv) {
    vec2 p = clamp(uv, 0.0, 1.0) * 2.0 - 1.0;
    float r2 = dot(p, p);
    p *= 1.0 + r2 * 0.06;
    return clamp(p * 0.5 + 0.5, vec2(0.0), vec2(1.0));
}

vec2 nodesLensDistortion(vec2 uv, float f) {
    vec2 p = clamp(uv, 0.0, 1.0) * 2.0 - 1.0;
    float r2 = dot(p, p);
    p *= 1.0 + clamp(f, -0.5, 0.5) * r2;
    return clamp(p * 0.5 + 0.5, vec2(0.0), vec2(1.0));
}

vec2 nodesGlitch(vec2 uv, float time, float amount) {
    float a = clamp(amount, 0.0, 1.0);
    float band = floor(uv.y * 24.0 + time * 4.0);
    float h = nodesHash11(band + floor(time * 12.0) * 17.0);
    float shift = step(0.85, h) * (h - 0.5) * a * 0.2;
    return clamp(uv + vec2(shift, 0.0), vec2(0.0), vec2(1.0));
}

float nodesSsao(sampler2D depth, sampler2D normals, vec2 uv, float radius, int samples) {
    int n = clamp(samples, 2, 16);
    vec2 texel = 1.0 / max(vec2(textureSize(depth, 0)), vec2(1.0));
    float dc = texture(depth, uv).r;
    vec3 nc = normalize(texture(normals, uv).xyz + vec3(1e-5));
    float occ = 0.0;
    for (int i = 0; i < 16; ++i) {
        if (i >= n) break;
        float a = nodesHash11(float(i) * 1.7 + 1.0) * 6.28318530718;
        float r = max(radius, 0.0) * float(i + 1) / float(n);
        vec2 o = vec2(cos(a), sin(a)) * r * texel;
        float ds = texture(depth, clamp(uv + o, vec2(0.0), vec2(1.0))).r;
        float dz = dc - ds;
        float horizon = max(dz - 0.0005, 0.0) / (r + 0.01);
        vec3 sampleDir = normalize(vec3(o, max(r * texel.x, 1e-4)));
        occ += clamp(horizon, 0.0, 1.0) * max(dot(nc, sampleDir), 0.0);
    }
    return clamp(1.0 - occ / float(n) * 2.0, 0.0, 1.0);
}

vec4 nodesDepthToWorldClip(float depth, vec2 uv, mat4 invViewProj) {
    vec4 p = invViewProj * vec4(uv * 2.0 - 1.0, clamp(depth, 0.0, 1.0) * 2.0 - 1.0, 1.0);
    return p / max(abs(p.w), 1e-5) * sign(p.w == 0.0 ? 1.0 : p.w);
}

vec3 nodesDepthToWorld(float depth, vec2 uv, mat4 invViewProj) {
    return nodesDepthToWorldClip(depth, uv, invViewProj).xyz;
}

vec3 nodesDepthToWorld(sampler2D depth, vec2 uv, mat4 invViewProj) {
    return nodesDepthToWorld(texture(depth, clamp(uv, 0.0, 1.0)).r, uv, invViewProj);
}

vec3 nodesDepthToWorldGlobal(sampler2D depth, vec2 uv) {
    return nodesDepthToWorld(depth, uv, frameUniforms.invViewProj);
}

vec3 nodesReconstructNormal(sampler2D depth, vec2 uv, mat4 invViewProj) {
    vec2 texel = 1.0 / max(vec2(textureSize(depth, 0)), vec2(1.0));
    vec3 c = nodesDepthToWorld(depth, uv, invViewProj);
    vec3 px = nodesDepthToWorld(depth, uv + vec2(texel.x, 0.0), invViewProj);
    vec3 py = nodesDepthToWorld(depth, uv + vec2(0.0, texel.y), invViewProj);
    return normalize(cross(px - c, py - c) + vec3(1e-6));
}

vec3 nodesReconstructNormalGlobal(sampler2D depth, vec2 uv) {
    return nodesReconstructNormal(depth, uv, frameUniforms.invViewProj);
}

vec3 nodesReconstructNormalGlobalScreen(sampler2D depth) {
    vec2 uv = gl_FragCoord.xy / max(vec2(textureSize(depth, 0)), vec2(1.0));
    return nodesReconstructNormalGlobal(depth, uv);
}

#endif // ONESTEP_NODES_SCREEN_GLSL
