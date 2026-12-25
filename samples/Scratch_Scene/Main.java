import onestep.assets.Assets;
import onestep.assets.Font;
import onestep.core.Config;
import onestep.core.Game;
import onestep.core.Input;
import onestep.core.Resources;
import onestep.core.Time;
import onestep.gfx.Camera;
import onestep.gfx.Scene;
import onestep.gfx2d.Canvas;
import onestep.math.Color;
import onestep.math.Vec3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * scratch_scene: a blank game scene built entirely with the onestep.* API.
 *
 * <p>Nothing is placed by the engine. Press 1/2/3 to add code-authored content,
 * C to toggle the OS cursor, P to cycle the game-mode plane, and J/K/L to switch
 * editor / FPS / platformer camera modes.</p>
 */
public class Main {
    private static final Camera.Plane[] PLANES = Camera.Plane.values();

    public static void main(String[] args) {
        Config cfg = Config.defaults()
                .title("OneStep - scratch_scene")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .sceneName("scratch_scene")
                .cursorVisible(true);
        Game game = Game.create(cfg);

        AutoCloseable scope = Resources.scope();
        Font font = Assets.font(findFont(), 16f);
        Resources.track(font);

        boolean[] cursorVisible = {true};
        boolean[] pbr = {false};
        boolean[] bloom = {true};
        boolean[] hud = {true};
        int[] planeIndex = {0};
        AtomicInteger frames = new AtomicInteger();

        game.onClose(() -> {
            try { scope.close(); } catch (Exception ignored) { }
        });

        game.loop((frame, dt) -> {
            int f = frames.incrementAndGet();
            Scene scene = frame.scene();
            Camera camera = frame.camera();

            if (Input.wasKeyPressed(Input.Key.ESCAPE)) { game.quit(); return; }
            if (Input.wasKeyPressed(Input.Key.C)) {
                cursorVisible[0] = !cursorVisible[0];
                Input.cursorVisible(cursorVisible[0]);
            }
            if (Input.wasKeyPressed(Input.Key.H)) hud[0] = !hud[0];
            if (Input.wasKeyPressed(Input.Key.P)) {
                planeIndex[0] = (planeIndex[0] + 1) % PLANES.length;
                camera.plane(PLANES[planeIndex[0]]);
            }
            if (Input.wasKeyPressed(Input.Key.NUM_1)) {
                scene.addBox(new Vec3(0f, 0f, -5f), new Vec3(1.5f, 1.5f, 1.5f));
            }
            if (Input.wasKeyPressed(Input.Key.NUM_2)) {
                scene.pointLight(new Vec3(0f, 2f, -3f), Color.rgb(1f, 0.72f, 0.35f), 14f, 12f);
            }
            if (Input.wasKeyPressed(Input.Key.NUM_3)) {
                scene.sun(Color.rgb(1f, 0.92f, 0.8f), 1.1f);
            }
            if (Input.wasKeyPressed(Input.Key.NUM_4)) {
                pbr[0] = !pbr[0];
                frame.features().pbr(pbr[0]);
            }
            if (Input.wasKeyPressed(Input.Key.NUM_5)) {
                bloom[0] = !bloom[0];
                frame.features().bloom(bloom[0]);
            }

            if (f == 30 && Boolean.getBoolean("onestep.sample.autoquit")) game.quit();

            Canvas c = frame.canvas().reset();
            if (!hud[0]) return;
            c.setFont(font).setFontSize(16f).setColor(Color.WHITE)
                    .drawString("scratch_scene - blank by default; all content comes from code", 18f, 24f);
            c.setColor(Color.rgb(0.75f, 0.84f, 0.95f))
                    .drawString("J editor | K FPS | L game | P plane=" + camera.plane()
                            + " | C cursor=" + (cursorVisible[0] ? "on" : "off"), 18f, 48f);
            c.drawString("1 box | 2 point light | 3 sun | 4 PBR=" + pbr[0]
                    + " | 5 feature help | H hud | ESC exit", 18f, 72f);
            c.drawString("mouseX=" + (int) Input.mouseX() + " mouseY=" + (int) Input.mouseY()
                    + " | entities=" + scene.entityCount() + " lights=" + scene.lightCount()
                    + " | " + Time.frameMsStats(), 18f, 96f);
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
