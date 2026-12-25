package onestep.gfx;

import onestep.math.Vec3;

/** Lightweight weather state; particle presets consume these values. */
public final class Weather {
    private static float rain, snow, lightningChance, windStrength;
    private static final Vec3 windDirection = new Vec3(1f, 0f, 0f);
    private static final Vec3 lightningColor = new Vec3(0.75f, 0.85f, 1f);
    private static float lightningFlash;

    private Weather() { }

    public static Weather rain(float intensity) { rain = Math.max(0f, intensity); return INSTANCE; }
    public static Weather snow(float intensity) { snow = Math.max(0f, intensity); return INSTANCE; }
    public static Weather wind(Vec3 direction, float strength) {
        if (direction != null) windDirection.set(direction);
        windStrength = Math.max(0f, strength);
        return INSTANCE;
    }
    public static Weather lightning(float chance) { lightningChance = Math.max(0f, Math.min(1f, chance)); return INSTANCE; }

    public static void update(float dt, java.util.Random random) {
        if (random == null) random = RANDOM;
        lightningFlash *= Math.max(0f, 1f - dt * 4f);
        if (lightningChance > 0f && random.nextFloat() < lightningChance * dt) lightningFlash = 1f;
    }

    public static float rain() { return rain; }
    public static float snow() { return snow; }
    public static Vec3 windDirection() { return windDirection; }
    public static float windStrength() { return windStrength; }
    public static float lightning() { return lightningFlash; }
    public static Vec3 lightningColor() { return lightningColor; }

    private static final java.util.Random RANDOM = new java.util.Random(0x51A5E);
    private static final Weather INSTANCE = new Weather();
}
