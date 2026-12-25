package onestep.gfx;

import onestep.core.Game;
import onestep.internal.gfx3d.DebugState;
import onestep.internal.gpu.FrameGpu;
import onestep.math.Aabb;
import onestep.math.Color;
import onestep.math.Vec3;

import java.util.function.Consumer;

/** Zero-cost-when-disabled debug drawing, category timers, graph rings and console commands. */
public final class Debug {
    private static final Vec3 ORIGIN = new Vec3();
    private static final Color WHITE = Color.WHITE;

    private Debug() { }

    private static DebugState state() { return DebugState.instance(); }

    // ------------------------------------------------------------ world helpers

    public static void line(Vec3 a, Vec3 b, Color color) { Draw3D.line(a, b, color); }
    public static void line(Vec3 a, Vec3 b, Color color, float width) { Draw3D.line(a, b, color, width); }
    public static void ray(Vec3 origin, Vec3 direction, float length, Color color) {
        Draw3D.ray(origin, direction, length, color);
    }
    public static void box(Aabb box, Color color) {
        if (state().wireframe) Draw3D.wireBox(box, color);
        else Draw3D.box(box, color);
    }
    public static void sphere(Vec3 center, float radius, Color color) {
        if (state().wireframe) Draw3D.wireSphere(center, radius, 16, color);
        else Draw3D.sphere(center, radius, 16, color);
    }
    public static void axes(Vec3 origin, float length) { Draw3D.axes(origin, length); }
    public static void arrow(Vec3 from, Vec3 to, Color color) { Draw3D.arrow(from, to, color); }
    public static void point(Vec3 p, float size, Color color) { Draw3D.point(p, color, size); }
    public static void text3d(Vec3 pos, String text) { Draw3D.text(text, pos, WHITE, 0.25f); }
    public static void text3d(Vec3 pos, String text, Color color, float size) {
        Draw3D.text(text, pos, color, size);
    }
    public static void grid(float extent) { Draw3D.grid(ORIGIN, extent, 8, Color.rgb(0.35f, 0.4f, 0.45f)); }
    public static void grid(Vec3 center, float extent, int divisions, Color color) {
        Draw3D.grid(center, extent, divisions, color);
    }
    public static void frustum(Vec3 eye, Vec3 forward, Vec3 up, float fovY, float aspect,
                               float near, float far, Color color) {
        Draw3D.frustum(eye, forward, up, fovY, aspect, near, far, color);
    }
    public static void path(Vec3[] points, Color color) {
        if (points == null) return;
        for (int i = 1; i < points.length; i++) Draw3D.line(points[i - 1], points[i], color);
    }

    // ------------------------------------------------------------- categories

    /**
     * Thin wrapper over the M3x DebugState category map. {@code enabled(false)} hides
     * category draws without creating a second debug drawer.
     */
    public static Category category(String name) { return new Category(name); }

    public static final class Category {
        private final String name;
        private Category(String name) { this.name = name; }
        public Category enabled(boolean on) {
            if (on) state().show(name, true);
            else state().hide(name);
            return this;
        }
        public boolean enabled() { return state().categoryEnabled(name); }
        public Category begin() { Debug.begin(name); return this; }
        public Category end() { Debug.end(name); return this; }
        public float timing() { return Debug.timing(name); }
    }

    public static void setLineWidth(float width) { Draw3D.setLineWidth(width); }
    public static void wireframe(boolean on) { state().wireframe = on; }
    public static void showNormals(boolean on) { state().showNormals = on; }
    public static void showChunks(boolean on) { state().showChunks = on; }
    public static void showBounds(boolean on) { state().showBounds = on; }
    public static void showLights(boolean on) { state().showLights = on; }
    public static void overlay(boolean on) { state().overlay = on; }
    public static void console(boolean on) { state().console = on; }
    public static void freezeCulling(boolean on) { state().freezeCulling = on; }

    public static void normal(Vec3 pos, Vec3 direction, float length) {
        if (!state().showNormals) return;
        Draw3D.ray(pos, direction, length, Color.rgb(0.3f, 0.9f, 1f));
    }
    public static void bounds(Aabb box, Color color) {
        if (state().showBounds) Draw3D.wireBox(box, color);
    }
    public static void chunk(Aabb box, Color color) {
        if (state().showChunks) Draw3D.wireBox(box, color);
    }
    public static void light(Vec3 position, Color color, float radius) {
        if (!state().showLights) return;
        Draw3D.point(position, color, Math.max(0.05f, radius * 0.08f));
        Draw3D.wireSphere(position, Math.max(0.05f, radius), 12, color);
    }

    // -------------------------------------------------------- timed ring / stats

    public static void begin(String category) { state().begin(category); }
    public static void end(String category) { state().end(category); }
    public static float timing(String category) { return state().timing(category); }
    public static void graph(String label, float value) { state().graph(label, value); }
    public static float graphLast(String label) { return state().graphLast(label); }
    public static float graphAverage(String label) { return state().graphAverage(label); }
    public static String stats() { return Draw3D.stats() + " | " + state().stats(); }
    public static String gpuTimings() {
        return FrameGpu.isInitialized() ? FrameGpu.instance().stats() : "GPU layer idle";
    }

    // ------------------------------------------------------------ console hooks

    public static void command(String name, Consumer<String[]> handler) { state().command(name, handler); }
    public static boolean execute(String name) { return state().execute(name); }
    public static void captureFrame(String path) {
        Game game = Game.current();
        if (game != null && game.renderer() != null && path != null) {
            game.renderer().captureNextFrame(path);
        }
    }
}
