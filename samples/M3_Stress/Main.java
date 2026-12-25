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
import onestep.world.BlockType;
import onestep.world.Grid;
import onestep.world.World;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * M3a stress sample: a reproducible voxel field with continuous seeded
 * place/remove churn. Initial geometry is intentionally coarse: the stress is
 * the edit stream and worker remeshing, not a multi-million-object constructor.
 */
public class Main {
    private static final Texture BRICKS = Assets.texture("tiles/bricks/diffuse.png");
    private static final BlockType STONE = BlockType.create("stress_stone")
            .texture(BRICKS).register();
    private static final BlockType GLASS = BlockType.create("stress_glass")
            .texture(BRICKS).opaque(false).transparent(true).solid(false).register();

    public static void main(String[] args) {
        Config cfg = Config.defaults()
                .title("OneStep M3a - Stress / continuous voxel edits")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .uploadBudgetMB(16);
        Game game = Game.create(cfg);

        String fontPath = findFont();
        AutoCloseable scope = Resources.scope();
        Font font = Assets.font(fontPath, 20f);
        Resources.track(font);

        World world = World.create(64 * Grid.VOXELS_PER_UNIT, 16 * Grid.VOXELS_PER_UNIT,
                64 * Grid.VOXELS_PER_UNIT);
        world.setMeshBudgetPerFrame(1.5f);
        long buildStart = System.nanoTime();
        // 32x24 unit floor on the 64-voxel grid: 768 opaque floor blocks.
        for (int gx = 0; gx < 32; gx++) {
            for (int gz = 0; gz < 24; gz++) world.place(STONE, gx * 64, 0, gz * 64);
        }
        // Low perimeter walls: a further 108 blocks.
        for (int gx = 0; gx < 32; gx++) {
            world.place(STONE, gx * 64, 64, 0);
            world.place(STONE, gx * 64, 64, 23 * 64);
        }
        for (int gz = 1; gz < 23; gz++) {
            world.place(STONE, 0, 64, gz * 64);
            world.place(STONE, 31 * 64, 64, gz * 64);
        }
        // Transparent shell for sorted draws.
        coarseShell(world, GLASS, 20, 4, 1, 27, 11, 4);
        double buildMs = (System.nanoTime() - buildStart) / 1_000_000.0;
        Log.info("M3_Stress initial build: %.2fms blocks=%d chunks=%d", buildMs,
                world.count(), world.chunkCount());

        AtomicInteger frames = new AtomicInteger();
        Random random = new Random(0x51A3);
        int[] edits = {0};
        int[] minimizeState = {0};
        boolean autoQuit = Boolean.getBoolean("onestep.sample.autoquit");
        boolean forceResize = Boolean.getBoolean("onestep.sample.forceResize");
        boolean forceF11 = Boolean.getBoolean("onestep.sample.forceF11");
        boolean forceMinimize = Boolean.getBoolean("onestep.sample.forceMinimize");
        int quitFrame = Integer.getInteger("onestep.sample.frames", 600);

        Timer.every(1f, () -> {
            if (!FrameGpu.isInitialized()) return;
            Log.info("M3_Stress stats: %.2fms build edits=%d worldBlocks=%d bytes/block=%.1f %s | %s",
                    buildMs, edits[0], world.count(), world.bytesPerPlacedBlock(),
                    world.meshStats(), FrameGpu.instance().stats());
        });
        game.onClose(() -> {
            try { scope.close(); } catch (Exception ignored) { }
            world.shutdownMesher();
        });

        game.loop((frame, dt) -> {
            int f = frames.incrementAndGet();
            if (autoQuit && f > quitFrame) { game.quit(); return; }
            if (Input.wasKeyPressed(Input.Key.ESCAPE)) { game.quit(); return; }
            if (forceResize && f == 40) game.coreWindow().toggleFullscreen();
            if (forceF11 && f == 80) game.coreWindow().toggleFullscreen();
            if (forceMinimize && f == 60 && minimizeState[0] == 0) {
                game.coreWindow().minimize();
                minimizeState[0] = 1;
                Log.info("M3_Stress minimized at frame %d", f);
            }
            if (forceMinimize && f == 100 && minimizeState[0] == 1) {
                game.coreWindow().restore();
                minimizeState[0] = 2;
                Log.info("M3_Stress restored at frame %d", f);
            }

            for (int i = 0; i < 4; i++) {
                int gx = 14 + random.nextInt(10);
                int gz = 14 + random.nextInt(6);
                int gy = 1 + random.nextInt(4);
                int vx = gx * 64, vy = gy * 64, vz = gz * 64;
                if ((edits[0] & 1) == 0) world.place(STONE, vx, vy, vz);
                else world.remove(vx, vy, vz);
                edits[0]++;
            }

            Canvas c = frame.canvas().reset();
            c.setFont(font).setFontSize(20f).setColor(Color.WHITE)
                    .drawString("M3a stress - seeded voxel churn, worker meshing, staged uploads", 24, 32);
            c.setColor(Color.rgb(0.75f, 0.82f, 0.0f))
                    .drawString(String.format("initial build %.2f ms | edits=%d | %s | bytes/block %.1f",
                            buildMs, edits[0], Time.frameMsStats(), world.bytesPerPlacedBlock()), 24, 60);
            c.drawString(world.meshStats(), 24, 88);
            c.drawString(FrameGpu.instance().stats(), 24, 112);
            c.drawString("minimized=" + game.coreWindow().isMinimized(), 24, 136);
        });

        game.run();
    }

    private static void coarseShell(World world, BlockType type,
                                    int x0, int z0, int y0, int x1, int z1, int y1) {
        for (int y = y0; y <= y1; y++) {
            for (int z = z0; z <= z1; z++) {
                for (int x = x0; x <= x1; x++) {
                    boolean shell = x == x0 || x == x1 || y == y0 || y == y1 || z == z0 || z == z1;
                    if (shell) world.place(type, x * 64, y * 64, z * 64);
                }
            }
        }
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
