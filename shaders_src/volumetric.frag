#version 450

layout(location = 0) in vec2 vUV;

layout(set = 0, binding = 0) uniform CameraUBO {
    mat4 view;
    mat4 proj;
    vec4 camPos;
    int tilesPerRow;
    int atlasSize;
    mat4 lightViewProj;
    vec4 shadowParams;
    mat4 invViewProj;
    vec4 renderFlags;
} cam;

layout(set = 0, binding = 1) uniform LightUBO {
    ivec4 counts;
    vec4 posRadius[8];
    vec4 colorIntensity[8];
    vec4 sunDirIntensity;
    vec4 sunColor;
    vec4 pointShadowParams[8];
} lights;

struct SpotLight {
    vec3 position;
    float coneCos;
    vec3 direction;
    float radius;
    vec3 color;
    float intensity;
    mat4 lightViewProj;
    int shadowIndex;
    float shadowBias;
    vec2 _pad;
};

layout(set = 0, binding = 2) readonly buffer SpotLightBuffer {
    SpotLight spots[];
};

layout(set = 0, binding = 3) uniform sampler2D sceneDepth;
layout(set = 0, binding = 4) uniform sampler2DShadow shadowMap;
layout(set = 0, binding = 5) uniform samplerCubeArrayShadow pointShadowMaps;

// params = density, max ray distance, step count, HG phase g.
// modes.x = directional raymarch, modes.y = point raymarch, modes.z = spot raymarch.
layout(push_constant) uniform PC {
    vec4 params;
    vec4 modes;
} pc;

layout(location = 0) out vec4 outColor;

const float PI = 3.14159265359;
const float INV_4PI = 1.0 / (4.0 * PI);

float sunVisibility(vec3 worldPos) {
    if (cam.shadowParams.y < 0.5 || lights.sunDirIntensity.w <= 0.0) return 1.0;
    vec4 lc = cam.lightViewProj * vec4(worldPos, 1.0);
    vec3 p = lc.xyz / lc.w;
    vec2 uv = p.xy * 0.5 + 0.5;
    float depth = p.z;
    if (depth < 0.0 || depth > 1.0 || uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) {
        return 1.0;
    }
    return texture(shadowMap, vec3(uv, depth - 0.0015));
}

/** Visibility of a volumetric sample from point light {@code slot}. */
float pointVisibility(int slot, vec3 p, vec3 L) {
    vec4 params = lights.pointShadowParams[slot];
    if (params.x < 0.0) return 1.0;
    vec3 lightPos = lights.posRadius[slot].xyz;
    vec3 lightToP = p - lightPos;
    float nearPlane = max(params.z, 0.01);
    float farPlane = max(lights.posRadius[slot].w, nearPlane + 0.01);
    float axisDist = max(max(abs(lightToP.x), abs(lightToP.y)), abs(lightToP.z));
    float depth = farPlane / (farPlane - nearPlane)
                * (1.0 - nearPlane / max(axisDist, nearPlane));
    // Cube directions point away from the light; L points toward it.
    return texture(pointShadowMaps, vec4(-L, params.x), clamp(depth - params.y, 0.0, 1.0));
}

float henyeyGreenstein(float cosTheta, float g) {
    float g2 = g * g;
    float denom = max(1.0 + g2 - 2.0 * g * cosTheta, 0.001);
    return (1.0 - g2) / (4.0 * PI * pow(denom, 1.5));
}

// Integrals of s(t)^k where s(t) = |a + t*d|^2 = t^2 + 2*b*t + c (|d| = 1).
float intS1(float t, float b, float c) {
    return t * t * t / 3.0 + b * t * t + c * t;
}

float intS2(float t, float b, float c) {
    float t2 = t * t, t3 = t2 * t, t4 = t3 * t, t5 = t4 * t;
    return t5 / 5.0 + b * t4 + (4.0 * b * b + 2.0 * c) * t3 / 3.0
         + 2.0 * b * c * t2 + c * c * t;
}

float intS3(float t, float b, float c) {
    float t2 = t * t, t3 = t2 * t, t4 = t3 * t, t5 = t4 * t;
    float t6 = t5 * t, t7 = t6 * t;
    return t7 / 7.0 + b * t6 + (12.0 * b * b + 3.0 * c) * t5 / 5.0
         + (2.0 * b * b * b + 3.0 * b * c) * t4
         + (4.0 * b * b * c + c * c) * t3
         + 3.0 * b * c * c * t2 + c * c * c * t;
}

/**
 * Exact integral of the point-light falloff window used by the PBR shader:
 *
 *   W(r) = clamp(1 - (r/R)^4, 0, 1)^2 / (r^2 + 1)
 *
 * along the segment [start, start + dir*segLen]. This is the non-raymarch path
 * for point lights and the radial part of the non-raymarch spot path.
 */
float pointLightIntegral(vec3 lightPos, float radius, vec3 start, vec3 dir, float segLen) {
    if (segLen <= 0.0 || radius <= 0.0) return 0.0;

    float R = max(radius, 0.01);
    float invR2 = 1.0 / (R * R);
    float invR4 = invR2 * invR2;
    float invR8 = invR4 * invR4;

    vec3 a = start - lightPos;
    float b = dot(a, dir);
    float c = dot(a, a);

    // Restrict to the portion of the ray inside the light radius: |a + t*d|^2 < R^2.
    float disc = b * b - c + R * R;
    if (disc <= 0.0) return 0.0;
    float sq = sqrt(disc);
    float t0 = max(0.0, -b - sq);
    float t1 = min(segLen, -b + sq);
    if (t1 <= t0) return 0.0;

    // Polynomial division of (1 - 2*s^2/R^4 + s^4/R^8) by (s + 1).
    float q3 = invR8;
    float q2 = -invR8;
    float q1 = -2.0 * invR4 + invR8;
    float q0 = 2.0 * invR4 - invR8;
    float rem = (1.0 - invR4) * (1.0 - invR4);

    float delta = max(c + 1.0 - b * b, 0.0001);
    float invSqrtDelta = inversesqrt(delta);

    // F(t) = q3*∫s^3 + q2*∫s^2 + q1*∫s + q0*t + rem*atan((t+b)/sqrt(delta))/sqrt(delta)
    float F0 = q3 * intS3(t0, b, c) + q2 * intS2(t0, b, c) + q1 * intS1(t0, b, c)
             + q0 * t0 + rem * atan((t0 + b) * invSqrtDelta) * invSqrtDelta;
    float F1 = q3 * intS3(t1, b, c) + q2 * intS2(t1, b, c) + q1 * intS1(t1, b, c)
             + q0 * t1 + rem * atan((t1 + b) * invSqrtDelta) * invSqrtDelta;
    return max(F1 - F0, 0.0);
}

/**
 * Returns the interval of the ray [0, maxT] that lies inside the world-space
 * forward cone. Clipping is done analytically against both the cone inequality
 * and the half-space in front of the light, so the cone stays anchored to the
 * light axis instead of changing shape with camera position.
 */
vec2 coneSegment(vec3 a, vec3 d, vec3 axis, float coneCos, float maxT) {
    vec2 invalid = vec2(1.0, 0.0);
    float c = clamp(coneCos, 0.0, 0.9999);
    float c2 = c * c;

    // Q(t) >= 0 is inside the double cone; the half-space below keeps only the
    // forward half. Their intersection with a ray is a single interval.
    float ad = dot(a, axis);
    float dd = dot(d, axis);
    float t0 = 0.0;
    float t1 = maxT;
    if (abs(dd) > 1e-6) {
        float th = -ad / dd;
        if (dd > 0.0) t0 = max(t0, th);
        else t1 = min(t1, th);
    } else if (ad <= 0.0) {
        return invalid;
    }

    float A = dd * dd - c2;
    float B = 2.0 * (ad * dd - c2 * dot(a, d));
    float C = ad * ad - c2 * dot(a, a);

    if (abs(A) < 1e-6) {
        if (abs(B) < 1e-6) {
            if (C < 0.0) return invalid;
        } else {
            // Linear boundary: Q(t) = B*t + C.
            float root = -C / B;
            if (B > 0.0) t0 = max(t0, root);
            else t1 = min(t1, root);
        }
    } else {
        float disc = B * B - 4.0 * A * C;
        if (disc < 0.0) return invalid;
        float sq = sqrt(disc);
        float r0 = (-B - sq) / (2.0 * A);
        float r1 = (-B + sq) / (2.0 * A);
        if (r0 > r1) { float tmp = r0; r0 = r1; r1 = tmp; }

        if (A > 0.0) {
            // Q >= 0 outside [r0, r1]. The forward half-space normally leaves
            // one side; keep the longer one if both survive numerically.
            float leftEnd = min(t1, r0);
            float rightStart = max(t0, r1);
            bool left = leftEnd > t0 + 1e-5;
            bool right = t1 > rightStart + 1e-5;
            if (left && right) {
                return leftEnd - t0 >= t1 - rightStart
                     ? vec2(t0, leftEnd) : vec2(rightStart, t1);
            }
            if (left) t1 = leftEnd;
            else if (right) t0 = rightStart;
            else return invalid;
        } else {
            // Q >= 0 between the roots.
            t0 = max(t0, r0);
            t1 = min(t1, r1);
        }
    }

    return t1 > t0 + 1e-5 ? vec2(t0, t1) : invalid;
}

float spotConeIntegral(SpotLight sp, vec3 start, vec3 dir, float rayLength, float coneCos) {
    vec2 seg = coneSegment(start - sp.position, dir, normalize(sp.direction),
                           coneCos, rayLength);
    if (seg.y <= seg.x) return 0.0;
    return pointLightIntegral(sp.position, sp.radius, start + dir * seg.x, dir, seg.y - seg.x);
}

void main() {
    float depth = texture(sceneDepth, vUV).r;
    vec4 clip = vec4(vUV * 2.0 - 1.0, depth, 1.0);
    vec4 world = cam.invViewProj * clip;
    vec3 endPos = world.xyz / max(abs(world.w), 0.00001) * sign(world.w);

    vec3 start = cam.camPos.xyz;
    vec3 delta = endPos - start;
    float totalLength = length(delta);
    bool sky = depth >= 0.99999;
    float rayLength = sky ? pc.params.y : min(totalLength, pc.params.y);
    vec3 dir = totalLength > 0.0001 ? delta / totalLength : vec3(0.0, 0.0, -1.0);

    vec3 sunL = normalize(lights.sunDirIntensity.xyz);
    float phase = henyeyGreenstein(dot(dir, sunL), clamp(pc.params.w, -0.95, 0.95));

    bool raymarchSun = pc.modes.x > 0.5;
    bool raymarchPoint = pc.modes.y > 0.5;
    bool raymarchSpot = pc.modes.z > 0.5;
    bool anyRaymarch = raymarchSun || raymarchPoint || raymarchSpot;

    int steps = clamp(int(pc.params.z), 4, 64);
    float stepLen = rayLength / float(steps);
    float density = max(pc.params.x, 0.0);

    float transmittance = 1.0;
    vec3 scattered = vec3(0.0);

    if (anyRaymarch) {
        for (int i = 0; i < steps; i++) {
            // Deterministic mid-step sampling: no per-pixel hash grain.
            vec3 p = start + dir * ((float(i) + 0.5) * stepLen);
            vec3 stepLight = vec3(0.0);

            if (raymarchSun) {
                stepLight += lights.sunColor.rgb * lights.sunDirIntensity.w
                           * sunVisibility(p) * phase;
            }

            if (raymarchPoint) {
                int count = min(lights.counts.x, 8);
                for (int j = 0; j < count; j++) {
                    vec3 toLight = lights.posRadius[j].xyz - p;
                    float radius = lights.posRadius[j].w;
                    float dist = length(toLight);
                    if (dist > radius) continue;
                    float ratio = dist / max(radius, 0.001);
                    float w = clamp(1.0 - ratio * ratio * ratio * ratio, 0.0, 1.0);
                    // Guard the coincident-sample case: a NaN cube direction can
                    // select a random face and show up as a one-frame light pop.
                    float visibility = pointVisibility(j, p, toLight / max(dist, 0.0001));
                    stepLight += lights.colorIntensity[j].rgb * lights.colorIntensity[j].w
                               * w * w / (dist * dist + 1.0) * INV_4PI * visibility;
                }
            }

            if (raymarchSpot) {
                int spotCount = min(lights.counts.y, 16);
                for (int j = 0; j < spotCount; j++) {
                    SpotLight sp = spots[j];
                    vec3 toLight = sp.position - p;
                    float dist = length(toLight);
                    if (dist > sp.radius) continue;
                    vec3 L = toLight / max(dist, 0.0001);
                    float cosAngle = dot(-L, sp.direction);
                    if (cosAngle < sp.coneCos) continue;
                    float cone = smoothstep(sp.coneCos, min(1.0, sp.coneCos + 0.02), cosAngle);
                    float ratio = dist / max(sp.radius, 0.001);
                    float w = clamp(1.0 - ratio * ratio * ratio * ratio, 0.0, 1.0);
                    stepLight += sp.color * sp.intensity * w * w * cone
                               / (dist * dist + 1.0) * INV_4PI;
                }
            }

            float extinction = density * stepLen;
            scattered += stepLight * density * stepLen * transmittance;
            transmittance *= exp(-extinction);
        }
    }

    if (!raymarchSun && lights.sunDirIntensity.w > 0.0) {
        // Analytic sun term: one shadow sample at mid-ray and the exact optical
        // depth integral for homogeneous fog.
        vec3 mid = start + dir * (rayLength * 0.5);
        float opticalDepth = 1.0 - exp(-density * rayLength);
        scattered += lights.sunColor.rgb * lights.sunDirIntensity.w
                   * sunVisibility(mid) * phase * opticalDepth;
    }

    // Non-raymarch point lights: exact radial integral over the whole ray.
    if (!raymarchPoint) {
        vec3 pointScatter = vec3(0.0);
        int count = min(lights.counts.x, 8);
        vec3 mid = start + dir * (rayLength * 0.5);
        for (int j = 0; j < count; j++) {
            float integral = pointLightIntegral(lights.posRadius[j].xyz, lights.posRadius[j].w,
                                                start, dir, rayLength);
            float visibility = 1.0;
            vec3 midToLight = lights.posRadius[j].xyz - mid;
            float midDist = length(midToLight);
            if (midDist > 0.0001 && midDist < lights.posRadius[j].w) {
                visibility = pointVisibility(j, mid, midToLight / midDist);
            }
            pointScatter += lights.colorIntensity[j].rgb * lights.colorIntensity[j].w
                          * integral * INV_4PI * visibility;
        }
        scattered += pointScatter * density * exp(-density * rayLength * 0.5);
    }

    // Non-raymarch spotlights: integrate the radial falloff only over the ray
    // interval that actually lies inside the world-space cone. The soft edge is
    // approximated by blending the outer cone with the slightly narrower inner
    // cone, so the cone is anchored to the light axis instead of the camera.
    if (!raymarchSpot) {
        vec3 spotScatter = vec3(0.0);
        int spotCount = min(lights.counts.y, 16);
        for (int j = 0; j < spotCount; j++) {
            SpotLight sp = spots[j];
            float outerCos = sp.coneCos;
            float innerCos = min(1.0, outerCos + 0.02);
            float outer = spotConeIntegral(sp, start, dir, rayLength, outerCos);
            float inner = spotConeIntegral(sp, start, dir, rayLength, innerCos);
            float integral = max(inner + 0.5 * max(outer - inner, 0.0), 0.0);
            spotScatter += sp.color * sp.intensity * integral * INV_4PI;
        }
        scattered += spotScatter * density * exp(-density * rayLength * 0.5);
    }

    outColor = vec4(scattered, 1.0);
}
