package onestep.gfx;

import onestep.assets.Texture;
import onestep.math.Color;
import onestep.math.Vec3;

/** Global environment/IBL settings. */
public final class Environment {
    private static final Color ambient = new Color(0.18f, 0.22f, 0.28f, 1f);
    private static final Color hemisphereSky = new Color(0.42f, 0.58f, 0.78f, 1f);
    private static final Color hemisphereGround = new Color(0.24f, 0.2f, 0.16f, 1f);
    private static Texture iblCubemap;
    private static Vec3 probePosition = new Vec3();
    private static float probeSize = 32f, exposure = 1f;
    private static boolean probeEnabled;

    private Environment() { }

    public static Environment ambient(Color value) {
        if (value != null) ambient.set(value);
        return INSTANCE;
    }
    public static Environment hemisphere(Color sky, Color ground, float intensity) {
        if (sky != null) hemisphereSky.set(sky);
        if (ground != null) hemisphereGround.set(ground);
        skyIntensity(intensity);
        return INSTANCE;
    }
    public static Environment reflectionProbe(Vec3 position, float size) {
        probePosition.set(position);
        probeSize = Math.max(0.1f, size);
        probeEnabled = true;
        core.Renderer renderer = core.Renderer.current();
        if (renderer != null) renderer.settings().environmentCubemap = true;
        return INSTANCE;
    }
    public static Environment ibl(Texture cubemap) {
        iblCubemap = cubemap;
        core.Renderer renderer = core.Renderer.current();
        if (renderer != null && cubemap != null) renderer.settings().ibl = true;
        return INSTANCE;
    }
    public static Environment exposure(float value) {
        exposure = Math.max(0f, value);
        return INSTANCE;
    }

    private static void skyIntensity(float value) {
        core.Renderer renderer = core.Renderer.current();
        if (renderer != null) renderer.settings().iblIntensity = Math.max(0f, value);
    }

    public static Color ambientColor() { return ambient; }
    public static Color hemisphereSky() { return hemisphereSky; }
    public static Color hemisphereGround() { return hemisphereGround; }
    public static Texture iblCubemap() { return iblCubemap; }
    public static Vec3 probePosition() { return probePosition; }
    public static float probeSize() { return probeSize; }
    public static boolean probeEnabled() { return probeEnabled; }
    public static float exposure() { return exposure; }

    private static final Environment INSTANCE = new Environment();
}
