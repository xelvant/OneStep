import onestep.assets.Assets;
import onestep.assets.Font;
import onestep.assets.Texture;
import onestep.core.Config;
import onestep.core.Game;
import onestep.core.Input;
import onestep.core.Log;
import onestep.core.Resources;
import onestep.core.Time;
import onestep.gfx2d.Canvas;
import onestep.internal.gpu.FrameGpu;
import onestep.math.Color;
import onestep.util.Timer;
import onestep.world.BlockShape;
import onestep.world.BlockType;
import onestep.world.Grid;
import onestep.world.RotationMode;
import onestep.world.World;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/** M3a shape sample: cubes, slabs, stairs, fences, pillars, custom boxes and transparent blocks. */
public class Main {
    private static final Texture BRICKS = Assets.texture("tiles/bricks/diffuse.png");
    private static final BlockType CUBE = BlockType.create("shape_cube")
            .texture(BRICKS).register();
    private static final BlockType SLAB = BlockType.create("shape_slab")
            .texture(BRICKS).shape(BlockShape.SLAB).register();
    private static final BlockType STAIRS = BlockType.create("shape_stairs")
            .texture(BRICKS).shape(BlockShape.STAIRS).rotatable(RotationMode.YAW4).register();
    private static final BlockType FENCE = BlockType.create("shape_fence")
            .texture(BRICKS).shape(BlockShape.FENCE).register();
    private static final BlockType PILLAR = BlockType.create("shape_pillar")
            .texture(BRICKS).shape(BlockShape.PILLAR).register();
    private static final BlockType GLASS = BlockType.create("shape_glass")
            .texture(BRICKS).opaque(false).transparent(true).solid(false).register();

    public static void main(String[] args) {
        Config cfg = Config.defaults()
                .title("OneStep M3a - Voxel block shapes")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .uploadBudgetMB(8);
        Game game = Game.create(cfg);

        String fontPath = findFont();
        AutoCloseable scope = Resources.scope();
        Font font = Assets.font(fontPath, 20f);
        Resources.track(font);

        World world = World.create(24 * Grid.VOXELS_PER_UNIT, 8 * Grid.VOXELS_PER_UNIT,
                24 * Grid.VOXELS_PER_UNIT);
        world.fillFloor(CUBE, 0, 0, 20 * 64, 12 * 64, 0);

        BlockType[] shapes = {CUBE, SLAB, STAIRS, FENCE, PILLAR, GLASS};
        for (int i = 0; i < shapes.length; i++) {
            world.place(shapes[i], (2 + i * 3) * 64, 64, 4 * 64);
        }
        world.place(STAIRS, 5 * 64, 64, 7 * 64);
        world.rotate(world.at(5 * 64, 64, 7 * 64), 2);

        AtomicInteger frames = new AtomicInteger();
        boolean autoQuit = Boolean.getBoolean("onestep.sample.autoquit");
        boolean forceResize = Boolean.getBoolean("onestep.sample.forceResize");
        boolean forceF11 = Boolean.getBoolean("onestep.sample.forceF11");
        int quitFrame = Integer.getInteger("onestep.sample.frames", 150);
        Timer.every(1f, () -> {
            if (FrameGpu.isInitialized()) {
                Log.info("M3_Shapes stats: %s | %s | %s", Time.frameMsStats(),
                        world.meshStats(), FrameGpu.instance().stats());
            }
        });
        game.onClose(() -> {
            try { scope.close(); } catch (Exception ignored) { }
            world.shutdownMesher();
        });

        game.loop((frame, dt) -> {
            int f = frames.incrementAndGet();
            if (autoQuit && f > quitFrame) {
                game.quit();
                return;
            }
            if (Input.wasKeyPressed(Input.Key.ESCAPE)) { game.quit(); return; }
            if (forceResize && f == 40) game.coreWindow().toggleFullscreen();
            if (forceF11 && f == 80) game.coreWindow().toggleFullscreen();

            Canvas c = frame.canvas().reset();
            c.setFont(font).setFontSize(20f).setColor(Color.WHITE)
                    .drawString("M3a shapes - cube / slab / stairs / fence / pillar / glass", 24, 32);
            c.setColor(Color.rgb(0.75f, 0.82f, 0.9f))
                    .drawString("WASD / Space / Shift move camera  |  middle-drag looks  |  ESC exits", 24, 60);
            c.drawString(world.meshStats(), 24, 96);
            c.drawString(Time.frameMsStats(), 24, 120);
            c.drawString(FrameGpu.instance().stats(), 24, 144);
        });

        game.run();
    }

    private static String findFont() {
        String[] candidates = {
                "fonts/DejaVuSans.ttf",
                "src/main/resources/fonts/DejaVuSans.ttf",
                "C:/Windows/Fonts/verdana.ttf",
                "C:/Windows/Fonts/arial.ttf"
        };
        for (String candidate : candidates) {
            if (candidate.startsWith("C:/")) {
                if (Files.exists(Path.of(candidate))) return candidate;
            } else if (Assets.exists(candidate)) return candidate;
        }
        return candidates[0];
    }
}
