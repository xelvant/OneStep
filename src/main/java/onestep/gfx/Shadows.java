package onestep.gfx;

/** Global shadow controls wired to the existing shadow passes. */
public final class Shadows {
    private static int sunCascades = 1;
    private static float sunDistance = 120f;
    private static float softness = 1f;
    private static float maxDistance = 160f;
    private static boolean staticBake;

    private Shadows() { }

    public static void setSunCascades(int cascades, float distance) {
        sunCascades = Math.max(1, Math.min(4, cascades));
        sunDistance = Math.max(1f, distance);
    }
    public static void setSoftness(float value) { softness = Math.max(0f, value); }
    public static void setMaxDistance(float value) { maxDistance = Math.max(1f, value); }
    public static void staticBake(boolean value) { staticBake = value; }

    public static int sunCascades() { return sunCascades; }
    public static float sunDistance() { return sunDistance; }
    public static float softness() { return softness; }
    public static float maxDistance() { return maxDistance; }
    public static boolean staticBake() { return staticBake; }

    /** Applies the master switch to the live renderer, if one exists. */
    public static void enabled(boolean value) {
        core.Renderer renderer = core.Renderer.current();
        if (renderer == null) return;
        core.RenderSettings s = renderer.settings();
        s.shadows = value;
        s.sunShadows = value;
        s.pointShadows = value;
        s.spotShadows = value;
    }
}
