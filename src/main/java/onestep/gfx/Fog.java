package onestep.gfx;

import onestep.math.Color;

/** Fog state backed by the existing fog uniforms in RenderSettings. */
public final class Fog {
    private static final Color color = new Color(0.62f, 0.72f, 0.82f, 1f);
    private static float start = 20f, end = 120f, density = 0.009f;
    private static float heightBase, heightFalloff = 0.1f;
    private static boolean volumetric, enabled;

    private Fog() { }

    public static Fog linear(float startDistance, float endDistance, Color value) {
        start = startDistance;
        end = Math.max(startDistance + 0.1f, endDistance);
        density = 1f / (end - start);
        if (value != null) color.set(value);
        volumetric = false;
        apply();
        return INSTANCE;
    }
    public static Fog exp(float value, Color c) {
        density = Math.max(0f, value);
        if (c != null) color.set(c);
        volumetric = false;
        apply();
        return INSTANCE;
    }
    public static Fog height(float base, float falloff) {
        heightBase = base;
        heightFalloff = Math.max(0f, falloff);
        apply();
        return INSTANCE;
    }
    public static Fog volumetric(boolean on, float value, float scatter) {
        volumetric = on;
        density = Math.max(0f, value);
        apply();
        if (scatter > 0f) {
            core.Renderer renderer = core.Renderer.current();
            if (renderer != null) renderer.settings().fogStrength = scatter;
        }
        return INSTANCE;
    }

    private static void apply() {
        enabled = density > 0f;
        core.Renderer renderer = core.Renderer.current();
        if (renderer == null) return;
        core.RenderSettings s = renderer.settings();
        s.fogDensity = density;
        s.volumetric = volumetric;
    }

    public static Color color() { return color; }
    public static float start() { return start; }
    public static float end() { return end; }
    public static float density() { return density; }
    public static float heightBase() { return heightBase; }
    public static float heightFalloff() { return heightFalloff; }
    public static boolean volumetricEnabled() { return volumetric; }
    public static boolean enabled() { return enabled; }

    private static final Fog INSTANCE = new Fog();
}
