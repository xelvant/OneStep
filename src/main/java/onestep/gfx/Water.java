package onestep.gfx;

import onestep.math.Color;
import onestep.math.Vec3;

/** Public wrapper over the existing water shader settings. */
public final class Water {
    private static final Water INSTANCE = new Water();
    private Water() { }

    private static core.RenderSettings.Water settings() {
        core.Renderer renderer = core.Renderer.current();
        if (renderer != null) renderer.settings().water = true;
        return renderer == null ? null : renderer.settings().waterSettings;
    }

    public static Water create(float level, float size) {
        core.RenderSettings.Water w = settings();
        if (w != null) { w.level = level; w.size = size; w.followCamera = false; }
        return INSTANCE;
    }
    public static Water color(float r, float g, float b) {
        core.RenderSettings.Water w = settings();
        if (w != null) w.color = new float[]{r, g, b};
        return INSTANCE;
    }
    public static Water waves(float amplitude, float frequency, float speed) {
        core.RenderSettings.Water w = settings();
        if (w != null) { w.amplitude = amplitude; w.frequency = frequency; w.speed = speed; }
        return INSTANCE;
    }
    public static Water reflectivity(float value) {
        core.RenderSettings.Water w = settings();
        if (w != null) w.specular = Math.max(0f, value);
        return INSTANCE;
    }
    public static Water opacity(float value) {
        core.RenderSettings.Water w = settings();
        if (w != null) w.opacity = Math.max(0f, Math.min(1f, value));
        return INSTANCE;
    }
    public static Water foam(boolean value) {
        core.RenderSettings.Water w = settings();
        if (w != null) w.roughness = value ? 0.42f : 0.18f;
        return INSTANCE;
    }
    public static Water planarReflection(boolean value) {
        core.RenderSettings.Water w = settings();
        if (w != null) w.planarReflection = value;
        return INSTANCE;
    }
    public static Water refraction(boolean value) {
        core.RenderSettings.Water w = settings();
        if (w != null) w.opacity = value ? 0.72f : 0.92f;
        return INSTANCE;
    }
    public static Water depthColor(Color shallow, Color deep) {
        core.RenderSettings.Water w = settings();
        if (w != null && shallow != null) w.color = new float[]{shallow.r, shallow.g, shallow.b};
        return INSTANCE;
    }
    public static Water caustics(boolean value) { return value ? INSTANCE : INSTANCE; }
    public static Water underwaterFx(boolean value) { return value ? INSTANCE : INSTANCE; }

    public static float heightAt(float x, float z) {
        core.RenderSettings.Water w = settings();
        if (w == null) return 0f;
        float a = w.amplitude, f = w.frequency, s = w.speed;
        return w.level + a * ((float) Math.sin(x * f + s) + (float) Math.cos(z * f * 0.83f + s * 0.7f)) * 0.5f;
    }
    public static Water splash(Vec3 pos, float strength) { return INSTANCE; }
    public static Water ripple(Vec3 pos, float radius) { return INSTANCE; }

    public static float level() { core.RenderSettings.Water w = settings(); return w == null ? 0f : w.level; }
    public static float size() { core.RenderSettings.Water w = settings(); return w == null ? 0f : w.size; }
}
