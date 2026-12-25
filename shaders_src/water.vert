#version 450

layout(location = 0) in vec3 inPos;

layout(set = 0, binding = 0) uniform CameraUBO {
    mat4 view;
    mat4 proj;
    vec4 camPos;
    int tilesPerRow;
    int atlasSize;
    mat4 lightViewProj;
    vec4 shadowParams;
    mat4 invViewProj;
} cam;

layout(set = 0, binding = 11) uniform WaterUBO {
    vec4 color;      // rgb = water colour, a = opacity
    vec4 waves;      // x amplitude, y frequency, z speed, w steepness
    vec4 placement;  // x centerX, y level, z centerZ, w size
    vec4 params;     // x reflectivity, y Fresnel power, z enabled, w time
} water;

layout(location = 0) out vec3 vWorldPos;
layout(location = 1) out vec3 vNormal;
layout(location = 2) out vec2 vUV;

float waveHeight(vec2 p, float t) {
    float amp = water.waves.x;
    float freq = water.waves.y;
    float speed = water.waves.z;
    float h = sin(p.x * freq + t * speed) * amp;
    h += sin(p.y * freq * 0.73 - t * speed * 1.27) * amp * 0.6;
    h += sin((p.x + p.y) * freq * 0.41 + t * speed * 0.7) * amp * 0.35;
    return h;
}

void main() {
    float size = max(water.placement.w, 0.001);
    vec2 local = inPos.xz * size;
    float t = water.params.w;

    // World-space sampling keeps the wave pattern anchored while the plane follows the camera.
    vec2 wp = vec2(water.placement.x + local.x, water.placement.z + local.y);
    float h = waveHeight(wp, t);
    float eps = 0.15;
    float hx = waveHeight(wp + vec2(eps, 0.0), t) - h;
    float hz = waveHeight(wp + vec2(0.0, eps), t) - h;
    vec3 n = normalize(vec3(-hx / eps * water.waves.w, 1.0, -hz / eps * water.waves.w));

    vec3 world = vec3(wp.x, water.placement.y + h, wp.y);
    vWorldPos = world;
    vNormal = n;
    vUV = inPos.xz + 0.5;
    gl_Position = cam.proj * cam.view * vec4(world, 1.0);
}
