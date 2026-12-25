import onestep.assets.Assets;
import onestep.assets.Font;
import onestep.assets.Texture;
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
import onestep.world.BlockType;
import onestep.world.Grid;
import onestep.world.World;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/** M3c lighting sample: sky/block propagation, true corner AO and runtime mode switches. */
public class Main {
    private static final Texture BRICKS = Assets.texture("tiles/bricks/diffuse.png");
    private static final BlockType STONE = BlockType.create("m3c_light_stone")
            .texture(BRICKS).register();
    private static final BlockType LAMP = BlockType.create("m3c_light_lamp")
            .texture(BRICKS).lightLevel(15).solid(false).opaque(false).register();

    private static final Vec3 LAMP_A = new Vec3(4f, 2.5f, 4f);
    private static final Vec3 LAMP_B = new Vec3(14f, 2.5f, 14f);
    private static final Aabb WALL_BOUNDS = new Aabb(10f, 1f, 4f, 11f, 3f, 16f);

    public static void main(String[] args) {
        Config cfg = Config.defaults()
                .title("OneStep M3c - Voxel lighting")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .uploadBudgetMB(8);
        Game game = Game.create(cfg);

        AutoCloseable scope = Resources.scope();
        Font font = Assets.font(findFont(), 18f);
        Resources.track(font);
        Debug.showLights(true);
        Debug.showBounds(true);
        Debug.overlay(true);
        Debug.category("m3c.lighting").enabled(true);

        World world = World.create(24 * Grid.VOXELS_PER_UNIT, 8 * Grid.VOXELS_PER_UNIT,
                24 * Grid.VOXELS_PER_UNIT);
        world.propagateLight(true);
        world.fillFloor(STONE, 0, 0, 20 * 64, 20 * 64, 0);

        // A wall with a gap: propagated light must wrap around the opening.
        for (int z = 4; z < 16; z++) {
            if (z >= 8 && z <= 10) continue;
            world.place(STONE, 10 * 64, 64, z * 64);
            world.place(STONE, 10 * 64, 2 * 64, z * 64);
        }
        world.place(LAMP, 4 * 64, 2 * 64, 4 * 64);
        world.place(LAMP, 14 * 64, 2 * 64, 14 * 64);
        world.setBlockLight(6 * 64 + 32, 3 * 64, 10 * 64 + 32, 15);
        world.relight();

        AtomicInteger frames = new AtomicInteger();
        boolean autoQuit = Boolean.getBoolean("onestep.sample.autoquit");
        boolean forceResize = Boolean.getBoolean("onestep.sample.forceResize");
        boolean forceF11 = Boolean.getBoolean("onestep.sample.forceF11");
        boolean noHud = Boolean.getBoolean("onestep.sample.noHud");
        int quitFrame = Integer.getInteger("onestep.sample.frames", 150);
        String capturePath = System.getProperty("onestep.sample.capturePath");
        int captureFrame = Integer.getInteger("onestep.sample.captureFrame", 60);

        game.onClose(() -> {
            try { scope.close(); } catch (Exception ignored) { }
            world.shutdownMesher();
        });

        game.loop((frame, dt) -> {
            int f = frames.incrementAndGet();
            world.applyLighting(); // non-blocking worker result pump

            if (f == 40) world.bakeAo(true);
            if (f == 70) world.propagateLight(true);
            if (f == 100) world.lighting(World.LightingMode.FLAT);

            Debug.begin("m3c.lighting");
            Debug.light(LAMP_A, Color.rgb(1f, 0.72f, 0.3f), 0.6f);
            Debug.light(LAMP_B, Color.rgb(1f, 0.72f, 0.3f), 0.6f);
            Debug.bounds(WALL_BOUNDS, Color.rgb(0.4f, 0.55f, 0.75f));
            Debug.end("m3c.lighting");

            if (capturePath != null && f == captureFrame) game.renderer().captureNextFrame(capturePath);
            if (forceResize && f == 40) game.coreWindow().toggleFullscreen();
            if (forceF11 && f == 80) game.coreWindow().toggleFullscreen();
            if (f == quitFrame) {
                Log.info("M3c_Lighting metrics frame=%d mode=%s | %s | %s | %s",
                        f, world.lighting(), Time.frameMsStats(), world.lightingStats(),
                        FrameGpu.instance().stats());
            }
            if (autoQuit && f > quitFrame) { game.quit(); return; }
            if (Input.wasKeyPressed(Input.Key.ESCAPE)) { game.quit(); return; }

            Canvas c = frame.canvas().reset();
            if (noHud) return;
            c.setFont(font).setFontSize(18f).setColor(Color.WHITE)
                    .drawString("M3c lighting - propagated sky/block light, corner AO, mode switches", 24, 30);
            c.setColor(Color.rgb(0.75f, 0.82f, 0.9f))
                    .drawString("ESC exit | mode=" + world.lighting() + " | " + world.lightingStats(), 24, 56);
            c.drawString(Time.frameMsStats(), 24, 82);
            c.drawString(world.meshStats(), 24, 106);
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
