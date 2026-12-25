import core.Renderer;
import game.ecs.Vec3f;
import onestep.assets.Assets;
import onestep.assets.Font;
import onestep.core.Config;
import onestep.core.Game;
import onestep.core.Input;
import onestep.core.Log;
import onestep.core.Resources;
import onestep.core.Time;
import onestep.gfx.Draw3D;
import onestep.gfx.Debug;
import onestep.gfx2d.Canvas;
import onestep.internal.gpu.FrameGpu;
import onestep.math.Aabb;
import onestep.math.Color;
import onestep.math.Vec3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/** M3x gallery: lines, planar polygons, solids, wireframes, text and markers. */
public class Main {
    private static final Vec3 ORIGIN = new Vec3();
    private static final Vec3 UP = new Vec3(0f, 1f, 0f);
    private static final Vec3 RIGHT = new Vec3(1f, 0f, 0f);
    private static final Vec3 FORWARD = new Vec3(0f, 0f, -1f);
    private static final Aabb BOX = new Aabb(-0.9f, 0f, -0.9f, 0.9f, 1.8f, 0.9f);
    private static final Vec3[] POLY = {
            new Vec3(-1.6f, 0.02f, 2.2f), new Vec3(-0.4f, 0.02f, 2.2f),
            new Vec3(-0.4f, 0.02f, 3.0f), new Vec3(-1.6f, 0.02f, 3.0f)
    };

    public static void main(String[] args) {
        Config cfg = Config.defaults()
                .title("OneStep M3x - Draw3D gallery")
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

        game.onClose(() -> {
            try { scope.close(); } catch (Exception ignored) { }
        });

        game.loop((frame, dt) -> {
            int f = frames.incrementAndGet();
            if (f == 1) game.renderer().getCamera().focusOn(new Vec3f(0f, 1f, 0f), 8f);

            if (capturePath != null && f == captureFrame) game.renderer().captureNextFrame(capturePath);

            Draw3D.resetState();
            Draw3D.setLineWidth(0.045f);
            Draw3D.grid(ORIGIN, 12f, 12, Color.rgb(0.24f, 0.29f, 0.34f));
            Draw3D.axes(new Vec3(-3f, 0.03f, -3f), 1.6f);

            Draw3D.setUnlit(true);
            Draw3D.line(new Vec3(-3f, 0.2f, 0f), new Vec3(-1f, 1.4f, 0f), Color.rgb(1f, 0.75f, 0.15f), 0.08f);
            Draw3D.line(new Vec3(-3f, 0.2f, -0.4f), new Vec3(-1f, 0.2f, -0.4f), Color.rgb(0.2f, 0.85f, 1f), 0.06f);
            Draw3D.ray(new Vec3(-3f, 0.15f, 1.6f), RIGHT, 2.4f, Color.rgb(0.4f, 1f, 0.6f));
            Draw3D.arrow(new Vec3(1.2f, 0.4f, -2f), new Vec3(3f, 1.6f, -2f), Color.rgb(1f, 0.4f, 0.7f));
            Draw3D.point(new Vec3(0f, 2.6f, 0f), Color.rgb(1f, 0.9f, 0.2f), 0.35f);
            Draw3D.polygon(POLY, POLY.length, Color.rgba(0.2f, 0.8f, 0.95f, 0.55f));
            Draw3D.text("DRAW3D GALLERY", new Vec3(-2.6f, 3.1f, 0f), Color.WHITE, 0.42f);
            Draw3D.text("LINES POLYGONS SOLIDS TEXT", new Vec3(-2.6f, 2.55f, 0f), Color.rgb(0.75f, 0.85f, 1f), 0.25f);

            Draw3D.setUnlit(false);
            Draw3D.setCull(Draw3D.CULL_BACK);
            Draw3D.box(BOX, Color.rgb(0.35f, 0.65f, 1f));
            Draw3D.setCull(Draw3D.CULL_NONE);
            Draw3D.sphere(new Vec3(2.4f, 0.9f, 1.7f), 0.9f, 18, Color.rgb(0.95f, 0.55f, 0.25f));
            Draw3D.wireSphere(new Vec3(2.4f, 0.9f, -1.8f), 0.8f, 16, Color.rgb(0.55f, 0.95f, 0.6f));
            Draw3D.disc(new Vec3(-2.4f, 0.04f, -2.2f), UP, 0.8f, 24, Color.rgb(0.9f, 0.4f, 0.85f));
            Draw3D.frustum(new Vec3(0f, 2.2f, 3.5f), FORWARD, UP, 0.9f, 16f / 9f, 0.2f, 2.8f,
                    Color.rgb(0.45f, 0.75f, 1f));

            if (f == 60 || f == quitFrame) {
                Log.info("M3x_Draw3DGallery metrics frame=%d | %s | %s | %s",
                        f, Debug.stats(), FrameGpu.instance().stats(), Time.frameMsStats());
            }
            if (forceResize && f == 80) game.coreWindow().toggleFullscreen();
            if (forceF11 && f == 100) game.coreWindow().toggleFullscreen();
            if (autoQuit && f > quitFrame) { game.quit(); return; }
            if (Input.wasKeyPressed(Input.Key.ESCAPE)) { game.quit(); return; }

            Canvas c = frame.canvas().reset();
            if (noHud) return;
            c.setFont(font).setFontSize(18f).setColor(Color.WHITE)
                    .drawString("M3x Draw3D gallery - immediate lines, polygons, solids, text", 24, 30);
            c.setColor(Color.rgb(0.75f, 0.82f, 0.9f))
                    .drawString("ESC exit | Draw3D state is frame-scoped | no Mesh/Material API in this milestone",
                            24, 56);
        });

        game.run();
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
