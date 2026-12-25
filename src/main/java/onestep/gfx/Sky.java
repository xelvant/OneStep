package onestep.gfx;

import onestep.assets.Texture;
import onestep.math.Color;
import onestep.math.Vec3;

/** Sky state. Cubemap/procedural modes retain their inputs for later GPU sky passes. */
public final class Sky {
    private static final Color top = new Color(0.18f, 0.36f, 0.72f, 1f);
    private static final Color horizon = new Color(0.72f, 0.82f, 0.92f, 1f);
    private static Texture cubemap;
    private static Vec3 sunDirection = new Vec3(0.38f, 0.86f, 0.34f);
    private static float turbidity = 2f, clouds, cloudSpeed, timeOfDay = 12f;
    private static boolean stars, autoSun = true;

    private Sky() { }

    public static Sky color(Color zenith, Color horizonColor) {
        if (zenith != null) top.set(zenith);
        if (horizonColor != null) horizon.set(horizonColor);
        return INSTANCE;
    }
    public static Sky cubemap(Texture value) { cubemap = value; return INSTANCE; }
    public static Sky procedural(Vec3 sunDir, float value) {
        if (sunDir != null) sunDirection.set(sunDir);
        turbidity = Math.max(0f, value);
        return INSTANCE;
    }
    public static Sky clouds(float density, float speed) { clouds = Math.max(0f, density); cloudSpeed = speed; return INSTANCE; }
    public static Sky stars(boolean value) { stars = value; return INSTANCE; }
    public static Sky timeOfDay(float hours) {
        timeOfDay = ((hours % 24f) + 24f) % 24f;
        if (autoSun) {
            float angle = (timeOfDay - 6f) / 24f * (float) (Math.PI * 2f);
            Vec3 n = new Vec3((float) Math.cos(angle), Math.max(0.02f, (float) Math.sin(angle)), 0.25f).norm();
            sunDirection.set(n);
            core.Renderer renderer = core.Renderer.current();
            if (renderer != null) renderer.setSun(1f, 0.96f, 0.88f, Math.max(0.05f, sunDirection.y), sunDirection);
        }
        return INSTANCE;
    }
    public static Sky autoSun(boolean value) { autoSun = value; return INSTANCE; }

    public static Color top() { return top; }
    public static Color horizonColor() { return horizon; }
    public static Texture cubemap() { return cubemap; }
    public static float turbidity() { return turbidity; }
    public static float clouds() { return clouds; }
    public static float cloudSpeed() { return cloudSpeed; }
    public static boolean stars() { return stars; }
    public static float timeOfDay() { return timeOfDay; }
    public static Vec3 sunDirection() { return sunDirection; }

    private static final Sky INSTANCE = new Sky();
}
