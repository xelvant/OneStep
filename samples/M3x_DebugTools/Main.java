import game.ecs.Vec3f;
import onestep.assets.Assets;
import onestep.assets.Font;
import onestep.core.Config;
import onestep.core.Game;
import onestep.core.Input;
import onestep.core.Log;
import onestep.core.Resources;
import onestep.core.Time;
import onestep.gfx.Debug;
import onestep.gfx2d.Canvas;
import onestep.internal.gpu.FrameGpu;
import onestep.math.Aabb;
import onestep.math.Color;
import onestep.math.Vec3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/** M3x Debug sample: timed ring, category toggles, graph rings and world helpers. */
public class Main {
    private static final Vec3 ORIGIN = new Vec3();
    private static final Vec3 UP = new Vec3(0f, 1f, 0f);
    private static final Vec3 FORWARD = new Vec3(0f, 0f, -1f);
    private static final Color[] RING = makeRing();
    private static final Aabb[] BOUNDS = {
            new Aabb(-2.5f, 0f, -2.5f, -1.3f, 1.2f, -1.3f),
            new Aabb(1.3f, 0f, 1.3f, 2.5f, 1.8f, 2.5f)
    };
    private static final Aabb[] CHUNKS = {
            new Aabb(-4f, 0f, -4f, 0f, 0.12f, 0f),
            new Aabb(0f, 0f, 0f, 4f, 0.12f, 4f)
    };
    private static final Vec3[] LIGHTS = {new Vec3(-2f, 2.8f, 1.5f), new Vec3(2f, 2.2f, -1.5f)};
    private static final Color[] LIGHT_COLORS = {Color.rgb(1f, 0.8f, 0.3f), Color.rgb(0.35f, 0.8f, 1f)};
    private static final Vec3[] NORMALS = {UP, new Vec3(1f, 0f, 0f), new Vec3(0f, 0f, 1f)};
    private static final Vec3[] PATH = {
            new Vec3(-3f, 0.15f, 2.5f), new Vec3(-1.5f, 0.6f, 1.2f),
            new Vec3(0.4f, 1.1f, 0.2f), new Vec3(2.2f, 0.5f, -1.6f)
    };

    public static void main(String[] args) {
        Config cfg = Config.defaults()
                .title("OneStep M3x - Debug tools")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .uploadBudgetMB(8);
        Game game = Game.create(cfg);
        AutoCloseable scope = Resources.scope();
        Font font = Assets.font(findFont(), 18f);
        Resources.track(font);

        AtomicInteger frames = new AtomicInteger();
        boolean autoQuit = Boolean.getBoolean("onestep.sample.autoquit");
        boolean forceF11 = Boolean.getBoolean("onestep.sample.forceF11");
        boolean forceResize = Boolean.getBoolean("onestep.sample.forceResize");
        boolean noHud = Boolean.getBoolean("onestep.sample.noHud");
        int quitFrame = Integer.getInteger("onestep.sample.frames", 140);
        int captureFrame = Integer.getInteger("onestep.sample.captureFrame", 60);
        String capturePath = System.getProperty("onestep.sample.capturePath");
        boolean[] boundsCommand = {false};

        game.onClose(() -> {
            try { scope.close(); } catch (Exception ignored) { }
        });

        Debug.command("bounds", ignored -> boundsCommand[0] = !boundsCommand[0]);
        Debug.showChunks(true);
        Debug.showLights(true);
        Debug.showNormals(true);
        Debug.showBounds(true);
        Debug.overlay(true);
        Debug.console(true);
        Debug.freezeCulling(false);

        game.loop((frame, dt) -> {
            int f = frames.incrementAndGet();
            if (f == 1) game.renderer().getCamera().focusOn(new Vec3f(0f, 1.2f, 0f), 9f);
            if (capturePath != null && f == captureFrame) game.renderer().captureNextFrame(capturePath);
            if (f == 30) Debug.execute("bounds");

            Debug.begin("sample");
            Debug.setLineWidth(0.045f);
            Debug.grid(10f);
            Debug.axes(new Vec3(-3f, 0.04f, -3f), 1.5f);
            Debug.frustum(new Vec3(0f, 2.6f, 3.6f), FORWARD, UP, 0.95f, 16f / 9f, 0.2f, 3f,
                    Color.rgb(0.45f, 0.75f, 1f));
            Debug.path(PATH, Color.rgb(0.25f, 0.9f, 0.65f));

            float sweep = Time.elapsed() * 0.65f;
            for (int i = 0; i < RING.length; i++) {
                float a0 = (float) (2.0 * Math.PI * i / RING.length) + sweep;
                float a1 = (float) (2.0 * Math.PI * (i + 1) / RING.length) + sweep;
                Debug.line(new Vec3((float) Math.cos(a0) * 2f, 1.5f + (float) Math.sin(a0) * 0.8f, 0f),
                        new Vec3((float) Math.cos(a1) * 2f, 1.5f + (float) Math.sin(a1) * 0.8f, 0f),
                        RING[i], 0.08f);
            }
            for (int i = 0; i < BOUNDS.length; i++) Debug.bounds(BOUNDS[i], Color.rgb(1f, 0.45f, 0.35f));
            for (int i = 0; i < CHUNKS.length; i++) Debug.chunk(CHUNKS[i], Color.rgb(0.35f, 0.55f, 0.95f));
            for (int i = 0; i < LIGHTS.length; i++) Debug.light(LIGHTS[i], LIGHT_COLORS[i], 0.8f);
            for (int i = 0; i < NORMALS.length; i++) Debug.normal(new Vec3(-2f + i, 0.1f, 2f), NORMALS[i], 0.7f);
            Debug.text3d(new Vec3(-2.8f, 3.2f, 0f), "DEBUG TOOLS", Color.WHITE, 0.42f);
            Debug.text3d(new Vec3(-2.8f, 2.7f, 0f), "TIMED RING CATEGORIES GRAPH", Color.rgb(0.7f, 0.85f, 1f), 0.22f);
            Debug.graph("ring", (float) Math.sin(sweep));
            Debug.graph("frame", (float) (Time.delta() * 1000.0));
            Debug.end("sample");

            if (f == 60 || f == quitFrame) {
                Log.info("M3x_DebugTools metrics frame=%d | %s | %s | %s",
                        f, Debug.stats(), FrameGpu.instance().stats(), Time.frameMsStats());
            }
            if (forceResize && f == 80) game.coreWindow().toggleFullscreen();
            if (forceF11 && f == 100) game.coreWindow().toggleFullscreen();
            if (autoQuit && f > quitFrame) { game.quit(); return; }
            if (Input.wasKeyPressed(Input.Key.ESCAPE)) { game.quit(); return; }

            Canvas c = frame.canvas().reset();
            if (noHud) return;
            c.setFont(font).setFontSize(18f).setColor(Color.WHITE)
                    .drawString("M3x Debug tools - timed ring, categories, graph rings, world helpers", 24, 30);
            c.setColor(Color.rgb(0.75f, 0.82f, 0.9f))
                    .drawString("ESC exit | Debug.command(\"bounds\") fires at frame 30 | no stress sample",
                            24, 56);
        });

        game.run();
    }

    private static Color[] makeRing() {
        Color[] colors = new Color[64];
        for (int i = 0; i < colors.length; i++) {
            colors[i] = Color.hsv(i * 360f / colors.length, 0.85f, 1f);
        }
        return colors;
    }

    private static String findFont() {
        String[] candidates = {"fonts/DejaVuSans.ttf", "src/main/resources/fonts/DejaVuSans.ttf",
                "C:/Windows/Fonts/verdana.ttf", "C:/Windows/Fonts/arial.ttf"};
        for (String candidate : candidates) {
            if (candidate.startsWith("C:/")) {
                if (Files.exists(Path.of(candidate))) return candidate;
            } else if (Assets.exists(candidate)) return candidate;
        }
        return candidates[0];
    }
}
