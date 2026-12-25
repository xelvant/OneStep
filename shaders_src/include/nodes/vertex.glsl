#ifndef ONESTEP_NODES_VERTEX_GLSL
#define ONESTEP_NODES_VERTEX_GLSL

// M5 node library: vertex displacement helpers.
// Requires globals.glsl to be included by the emitter. The global frame block
// frameUniforms supplies:
//   vec4  windDirection_strength  (xyz = world direction, w = global wind multiplier)
//   mat4  view           (camera view matrix, used by the billboard default)
// Time is always passed explicitly from ShaderBuilder.time().

vec3 nodesWindSway(vec3 p, float strength, float speed, float heightMask, float t) {
    vec4 wd = frameUniforms.windDirection_strength;
    vec3 dir = wd.xyz;
    float len = length(dir.xz);
    dir = len > 1e-4 ? dir / len : vec3(1.0, 0.0, 0.0);
    float globalStrength = max(frameUniforms.windDirection_strength.w, 0.0);
    float phase = dot(p.xz, dir.xz) * 0.45 + t * max(speed, 0.0) * 2.0;
    float sway = sin(phase) * 0.7 + sin(phase * 2.13 + 1.7) * 0.3;
    return p + dir * (sway * max(strength, 0.0) * globalStrength * clamp(heightMask, 0.0, 1.0));
}

// Default overload: strength / speed / height mask all come from globals.
vec3 nodesWindSwayGlobal(vec3 p, float t) {
    float speed = abs(frameUniforms.windDirection_strength.w) > 1e-4
                ? frameUniforms.windDirection_strength.w : 1.0;
    return nodesWindSway(p, 1.0, speed, clamp(p.y, 0.0, 1.0), t);
}

vec3 nodesWaveDisplace(vec3 p, float amplitude, float frequency, float t) {
    float f = max(frequency, 1e-4);
    float a = max(amplitude, 0.0);
    vec3 offset;
    offset.x = sin(p.z * f + t * 1.7) * a * 0.35;
    offset.y = (sin(p.x * f + t * 1.3) + sin(p.z * f * 0.7 - t * 0.9) * 0.6) * a * 0.5;
    offset.z = sin((p.x + p.z) * f * 0.6 - t * 1.1) * a * 0.35;
    return p + offset;
}

// mode: 0 = fully camera facing, 1 = Y-axis billboard, 2 = screen aligned.
// p is a local offset (x = right, y = up, z = forward).
vec3 nodesBillboardVertex(vec3 p, vec3 right, vec3 up, int mode) {
    int m = clamp(mode, 0, 2);
    vec3 side = normalize(right + vec3(1e-6));
    vec3 vertical = m == 2 ? vec3(0.0, 1.0, 0.0) : normalize(up + vec3(1e-6));
    return side * p.x + vertical * p.y + (m == 0 ? vec3(0.0) : vec3(0.0, 0.0, p.z));
}

vec3 nodesBillboardVertexGlobal(vec3 p, int mode) {
    // Rows of the view matrix are the camera basis vectors in world space.
    vec3 right = normalize(vec3(frameUniforms.view[0][0], frameUniforms.view[1][0], frameUniforms.view[2][0]) + vec3(1e-6));
    vec3 up = normalize(vec3(frameUniforms.view[0][1], frameUniforms.view[1][1], frameUniforms.view[2][1]) + vec3(1e-6));
    return nodesBillboardVertex(p, right, up, mode);
}

vec3 nodesBendAlong(vec3 p, float curve) {
    float c = clamp(curve, -2.0, 2.0);
    float h = max(p.y, 0.0);
    vec3 q = p;
    q.x += c * h * h * 0.5;
    q.z += c * h * h * 0.25;
    return q;
}

vec3 nodesScaleByDistance(vec3 p, vec3 viewPos, float nearDist, float farDist) {
    float d = length(viewPos);
    float a = max(nearDist, 0.0);
    float b = max(farDist, a + 1e-3);
    float s = 1.0 - smoothstep(a, b, d) * 0.75;
    return p * s;
}

vec3 nodesVertexAnim(vec3 p, sampler2D tex, float t, vec2 uv) {
    vec3 offset = texture(tex, clamp(uv + vec2(t * 0.01, 0.0), vec2(0.0), vec2(1.0))).xyz * 2.0 - 1.0;
    float pulse = sin(t * 6.28318530718 + dot(p, vec3(0.7, 1.3, 0.4))) * 0.5 + 0.5;
    return p + offset * pulse;
}

vec3 nodesJelly(vec3 p, float amplitude, float t) {
    float a = max(amplitude, 0.0);
    vec3 q = p;
    q.x += sin(t * 5.0 + p.y * 3.0) * a * 0.25;
    q.z += cos(t * 4.3 + p.y * 2.6) * a * 0.25;
    q.y += sin(t * 7.1 + p.x * 4.0) * a * 0.10;
    return q;
}

vec3 nodesSquash(vec3 p, float amount) {
    float s = clamp(amount, -0.9, 0.9);
    return vec3(p.x * (1.0 + s * 0.5), p.y * (1.0 - s), p.z * (1.0 + s * 0.5));
}

vec3 nodesExplode(vec3 p, float t) {
    vec3 dir = normalize(p + vec3(1e-5));
    return p + dir * max(t, 0.0);
}

#endif // ONESTEP_NODES_VERTEX_GLSL
