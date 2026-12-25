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
import onestep.gfx2d.Canvas;
import onestep.internal.gpu.FrameGpu;
import onestep.math.Aabb;
import onestep.math.Color;
import onestep.math.Vec3;
import onestep.world.BlockType;
import onestep.world.Grid;
import onestep.world.Structure;
import onestep.world.StructureSource;
import onestep.world.World;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * M3b runtime sample: load a saved structure source and stamp it into an otherwise empty world.
 * No terrain generator, no streaming and no editor wireframe are involved.
 */
public class Main {
    private static final String TEX = "tiles/bricks/diffuse.png";

    // This name must match the palette written by runM3bStructureEditor. Structure.load skips
    // unknown block names on purpose, so a runtime app registers the types its structures use.
    private static final BlockType WIRE_STONE = BlockType.create("wire_stone")
            .size(1f, 1f, 1f).texture(Assets.texture(TEX)).register();

    private static final int MARGIN_VOX = 8 * Grid.VOXELS_PER_UNIT;
    private static final int MIN_WORLD_VOX = 12 * Grid.VOXELS_PER_UNIT;

    public static void main(String[] args) {
        Path source = Path.of(System.getProperty("onestep.sample.structure",
                "src/main/resources/structures/demo_hut.structure.json"));
        Path cache = cacheFor(source);
        if (!Files.exists(source)) {
            throw new IllegalStateException("Missing structure source: " + source
                    + ". Run runM3bStructureEditor with forceSave first, or pass"
                    + " --system-prop=onestep.sample.structure=<json>");
        }

        // Setup-time load only: JSON is compiled into the private .struct cache when stale, and
        // neither the render loop nor the worker threads parse JSON every frame.
        Structure structure = StructureSource.loadOrCompile(source, cache);
        Log.info("M3b_StructureUse: loaded '%s' from %s (%d blocks) cache=%s",
                structure.name(), source, structure.blockCount(), cache);

        Aabb bounds = structure.bounds();
        int minX = (int) Math.floor(bounds.minX), minY = (int) Math.floor(bounds.minY);
        int minZ = (int) Math.floor(bounds.minZ);
        int spanX = Math.max(1, (int) Math.ceil(bounds.maxX - bounds.minX));
        int spanY = Math.max(1, (int) Math.ceil(bounds.maxY - bounds.minY));
        int spanZ = Math.max(1, (int) Math.ceil(bounds.maxZ - bounds.minZ));
        int flatSpan = Math.max(spanX, spanZ);

        World world = World.create(
                Math.max(MIN_WORLD_VOX, flatSpan + 2 * MARGIN_VOX),
                Math.max(MIN_WORLD_VOX, spanY + 2 * MARGIN_VOX),
                Math.max(MIN_WORLD_VOX, flatSpan + 2 * MARGIN_VOX));

        Vec3 origin = new Vec3(MARGIN_VOX - minX, MARGIN_VOX - minY, MARGIN_VOX - minZ);
        int placed = world.stamp(structure, origin);
        Log.info("M3b_StructureUse: stamped %d/%d blocks at voxel origin %d,%d,%d",
                placed, structure.blockCount(), (int) origin.x, (int) origin.y, (int) origin.z);

        float centerX = (origin.x + bounds.minX + (bounds.maxX - bounds.minX) * 0.5f) / Grid.VOXELS_PER_UNIT;
        float centerY = (origin.y + bounds.minY + (bounds.maxY - bounds.minY) * 0.5f) / Grid.VOXELS_PER_UNIT;
        float centerZ = (origin.z + bounds.minZ + (bounds.maxZ - bounds.minZ) * 0.5f) / Grid.VOXELS_PER_UNIT;
        float radius = Math.max(flatSpan, spanY) / (float) Grid.VOXELS_PER_UNIT;
        Vec3f focus = new Vec3f(centerX, centerY, centerZ);

        Config cfg = Config.defaults()
                .title("OneStep M3b - Structure in a blank scene")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .uploadBudgetMB(8);
        Game game = Game.create(cfg);

        AutoCloseable scope = Resources.scope();
        Font font = Assets.font(findFont(), 18f);
        Resources.track(font);

        AtomicInteger frames = new AtomicInteger();
        int[] rotation = {0};
        boolean[] mirrored = {false};
        boolean autoQuit = Boolean.getBoolean("onestep.sample.autoquit");
        boolean forceResize = Boolean.getBoolean("onestep.sample.forceResize");
        int quitFrame = Integer.getInteger("onestep.sample.frames", 180);

        Runnable restamp = () -> {
            world.clear();
            int n = world.stamp(structure, origin, rotation[0], mirrored[0]);
            Log.info("M3b_StructureUse: re-stamped %d blocks rot=%d mirror=%s",
                    n, rotation[0], mirrored[0]);
        };

        game.onClose(() -> {
            try { scope.close(); } catch (Exception ignored) { }
            world.shutdownMesher();
        });

        game.loop((frame, dt) -> {
            int f = frames.incrementAndGet();
            if (f == 1) game.renderer().getCamera().focusOn(focus, radius);

            if (f % 60 == 0) {
                Log.info("M3b_StructureUse stats frame=%d blocks=%d/%d | %s | %s | %s",
                        f, world.count(), structure.blockCount(), world.meshStats(),
                        FrameGpu.instance().stats(), Time.frameMsStats());
            }
            if (autoQuit && f > quitFrame) { game.quit(); return; }
            if (Input.wasKeyPressed(Input.Key.ESCAPE)) { game.quit(); return; }
            if (forceResize && f == 40) game.coreWindow().toggleFullscreen();

            if (Input.wasKeyPressed(Input.Key.P)) restamp.run();
            if (Input.wasKeyPressed(Input.Key.R)) {
                rotation[0] = (rotation[0] + 1) & 3;
                restamp.run();
            }
            if (Input.wasKeyPressed(Input.Key.M)) {
                mirrored[0] = !mirrored[0];
                restamp.run();
            }
            if (Input.wasKeyPressed(Input.Key.C)) {
                world.clear();
                Log.info("M3b_StructureUse: cleared world");
            }

            Canvas c = frame.canvas().reset();
            c.setFont(font).setFontSize(18f).setColor(Color.WHITE)
                    .drawString("M3b structure runtime - JSON source -> World.stamp (blank scene)", 24, 30);
            c.setColor(Color.rgb(0.75f, 0.82f, 0.9f))
                    .drawString("P restamp  R rotate 90  M mirror  C clear | WASD/Space/Shift + middle-drag camera | ESC exit",
                            24, 56);
            c.drawString("source: " + source + "   cache: " + cache, 24, 82);
            c.drawString("structure=" + structure.blockCount() + " blocks  placed=" + placed
                            + "  world=" + world.count() + "  rot=" + rotation[0]
                            + "  mirror=" + mirrored[0],
                    24, 106);
            c.drawString(world.meshStats(), 24, 130);
            c.drawString(FrameGpu.instance().stats(), 24, 154);
            c.drawString(Time.frameMsStats(), 24, 178);
        });

        game.run();
    }

    private static Path cacheFor(Path source) {
        String name = source.getFileName().toString();
        String base;
        if (name.endsWith(".structure.json")) {
            base = name.substring(0, name.length() - ".structure.json".length());
        } else {
            int dot = name.lastIndexOf('.');
            base = dot > 0 ? name.substring(0, dot) : name;
        }
        return Path.of("build", "generated", "structure-cache", base + ".struct");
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
