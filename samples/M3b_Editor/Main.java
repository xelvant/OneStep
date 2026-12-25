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
import onestep.world.Clipboard;
import onestep.world.Grid;
import onestep.world.RayHit;
import onestep.world.Structure;
import onestep.world.World;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/** M3b editor sample: M3_Floor controls plus editing tools, undo/redo and a .struct round-trip. */
public class Main {
    private static final String TEX = "tiles/bricks/diffuse.png";
    private static final BlockType STONE = BlockType.create("editor_stone")
            .size(1f, 1f, 1f).texture(Assets.texture(TEX)).register();
    private static final BlockType MARK = BlockType.create("editor_marker")
            .size(1f, 1f, 1f).texture(Assets.texture(TEX)).tint(Color.rgb(0.3f, 1f, 1f)).register();
    private static final Path SAVE_DIR = Path.of("build", "m3b", "editor-world");
    private static final Path STRUCT_PATH = Path.of("build", "m3b", "editor-kit.struct");

    public static void main(String[] args) {
        Config cfg = Config.defaults()
                .title("OneStep M3b - Editor / tools, undo, structures")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .uploadBudgetMB(8);
        Game game = Game.create(cfg);

        AutoCloseable scope = Resources.scope();
        Font font = Assets.font(findFont(), 18f);
        Resources.track(font);

        World initialWorld = World.create(32 * Grid.VOXELS_PER_UNIT, 8 * Grid.VOXELS_PER_UNIT,
                32 * Grid.VOXELS_PER_UNIT);
        initialWorld.fillFloor(STONE, 0, 0, 20 * 64, 20 * 64, 0);

        Structure kit = Structure.create("editor_kit")
                .fill(STONE, new Vec3(0, 0, 0), new Vec3(3 * 64, 64, 2 * 64))
                .block(MARK, new Vec3(2 * 64, 2 * 64, 64))
                .door(new Vec3(64, 64, 0), 4, MARK);
        kit.connector("entrance", new Vec3(64, 64, 0), 4);
        try {
            Files.createDirectories(STRUCT_PATH.getParent());
            kit.save(STRUCT_PATH);
            Structure roundTrip = Structure.load(STRUCT_PATH);
            initialWorld.stamp(roundTrip, new Vec3(6 * 64, 64, 6 * 64), 0, false);
            Log.info("M3b_Editor: .struct round-trip %s -> %d blocks, %d connectors",
                    STRUCT_PATH, roundTrip.blocks().size(), roundTrip.connectors().size());
        } catch (Exception e) {
            Log.warn("M3b_Editor: .struct round-trip failed: %s", e);
        }

        AtomicInteger frames = new AtomicInteger();
        RayHit hit = new RayHit();
        World[] worlds = {initialWorld};
        Clipboard[] clipboard = {null};
        int[] rotation = {0}, mirrorAxis = {0}, minimizeState = {0};
        boolean[] mirror = {false};
        boolean autoQuit = Boolean.getBoolean("onestep.sample.autoquit");
        boolean forceSave = Boolean.getBoolean("onestep.sample.forceSave");
        boolean forceLoad = Boolean.getBoolean("onestep.sample.forceLoad");
        boolean forceUndo = Boolean.getBoolean("onestep.sample.forceUndo");
        boolean forceResize = Boolean.getBoolean("onestep.sample.forceResize");
        boolean forceF11 = Boolean.getBoolean("onestep.sample.forceF11");
        boolean forceMinimize = Boolean.getBoolean("onestep.sample.forceMinimize");
        int quitFrame = Integer.getInteger("onestep.sample.frames", 180);

        game.onClose(() -> {
            try { scope.close(); } catch (Exception ignored) { }
            worlds[0].shutdownMesher();
        });

        game.loop((frame, dt) -> {
            int f = frames.incrementAndGet();
            World world = worlds[0];
            if (f % 60 == 0) Log.info("M3b_Editor stats frame=%d %s | %s | %s",
                    f, Time.frameMsStats(), world.meshStats(), FrameGpu.instance().stats());
            if (autoQuit && f > quitFrame) { game.quit(); return; }
            if (Input.wasKeyPressed(Input.Key.ESCAPE)) { game.quit(); return; }
            if (forceSave && f == 30) {
                world.save(SAVE_DIR);
                Log.info("M3b_Editor: forced save %s hash=%s", SAVE_DIR, Long.toHexString(world.contentHash()));
            }
            if (forceUndo && f == 40) world.undo();
            if (forceUndo && f == 45) world.redo();
            if (forceLoad && f == 60) {
                worlds[0] = World.load(SAVE_DIR);
                world = worlds[0];
                Log.info("M3b_Editor: forced load %s hash=%s", SAVE_DIR, Long.toHexString(world.contentHash()));
            }
            if (forceResize && f == 70) game.coreWindow().toggleFullscreen();
            if (forceF11 && f == 90) game.coreWindow().toggleFullscreen();
            if (forceMinimize && f == 100 && minimizeState[0] == 0) {
                game.coreWindow().minimize(); minimizeState[0] = 1;
            }
            if (forceMinimize && f == 130 && minimizeState[0] == 1) {
                game.coreWindow().restore(); minimizeState[0] = 2;
            }

            int hx = 0, hy = 0, hz = 0;
            boolean onBlock = Input.mouseBlock(12f, hit);
            if (onBlock) {
                hx = hit.block.vx; hy = hit.block.vy; hz = hit.block.vz;
                if (Input.wasKeyPressed(Input.Key.B) || (forceUndo && f == 20)) {
                    world.place(STONE, hx + normalDx(hit.face) * 64,
                            hy + normalDy(hit.face) * 64, hz + normalDz(hit.face) * 64);
                }
                if (Input.wasKeyPressed(Input.Key.V)) world.remove(hx, hy, hz);
                if (Input.wasKeyPressed(Input.Key.X)) {
                    world.fillCone(MARK, new Vec3(hx, hy + 64, hz), 3 * 64, 3 * 64);
                    world.undo();
                    world.redo();
                }
                if (Input.wasKeyPressed(Input.Key.C) || (forceUndo && f == 25)) {
                    clipboard[0] = world.copy(new Aabb(hx - 2 * 64, hy, hz - 2 * 64,
                            hx + 3 * 64, hy + 3 * 64, hz + 3 * 64));
                }
                if (Input.wasKeyPressed(Input.Key.P) && clipboard[0] != null) {
                    world.paste(clipboard[0], new Vec3(hx + 64, hy, hz + 64),
                            rotation[0], mirrorAxis[0], mirror[0]);
                }
            }

            if (Input.wasKeyPressed(Input.Key.R)) {
                if (clipboard[0] != null) rotation[0] = (rotation[0] + 1) & 3;
                else Assets.reload(Assets.texture(TEX));
            }
            if (Input.wasKeyPressed(Input.Key.M)) {
                mirror[0] = !mirror[0];
                mirrorAxis[0] = (mirrorAxis[0] + 1) % 3;
            }
            boolean ctrl = Input.isKeyDown(Input.Key.CONTROL);
            if (ctrl && Input.wasKeyPressed(Input.Key.Z)) world.undo();
            if (ctrl && Input.wasKeyPressed(Input.Key.Y)) world.redo();
            if (Input.wasKeyPressed(Input.Key.F5)) {
                world.save(SAVE_DIR);
                Log.info("M3b_Editor: saved %s hash=%s", SAVE_DIR, Long.toHexString(world.contentHash()));
            }
            if (Input.wasKeyPressed(Input.Key.F9)) {
                worlds[0] = World.load(SAVE_DIR);
                world = worlds[0];
                Log.info("M3b_Editor: loaded %s hash=%s", SAVE_DIR, Long.toHexString(world.contentHash()));
            }

            Canvas c = frame.canvas().reset();
            c.setFont(font).setFontSize(18f).setColor(Color.WHITE)
                    .drawString("M3b editor - tools / undo / structures", 24, 30);
            c.setColor(Color.rgb(0.75f, 0.82f, 0.9f))
                    .drawString("WASD/Space/Shift + middle-drag camera | ESC exit", 24, 56)
                    .drawString("B place  V remove  X cone+undo/redo  C copy  P paste  R rotate/reload  M mirror", 24, 80)
                    .drawString("Ctrl+Z undo  Ctrl+Y redo  F5 save  F9 load", 24, 104);
            c.drawString("history depth=" + world.history(1000).size()
                            + " | blocks=" + world.count() + " | hash=" + Long.toHexString(world.contentHash()),
                    24, 132);
            c.drawString("clipboard=" + (clipboard[0] == null ? "none" : clipboard[0].size() + " blocks")
                            + " | rot=" + rotation[0] + " mirror=" + mirror[0] + " axis=" + mirrorAxis[0],
                    24, 156);
            c.drawString("mouse block: " + (onBlock
                            ? String.format("%d,%d,%d face=%d", hx, hy, hz, hit.face) : "none"), 24, 180);
            c.drawString(world.meshStats(), 24, 204);
            c.drawString(FrameGpu.instance().stats(), 24, 228);
            c.drawString(Time.frameMsStats(), 24, 252);
        });

        game.run();
    }

    private static int normalDx(int face) { return face == 0 ? 1 : face == 1 ? -1 : 0; }
    private static int normalDy(int face) { return face == 2 ? 1 : face == 3 ? -1 : 0; }
    private static int normalDz(int face) { return face == 4 ? 1 : face == 5 ? -1 : 0; }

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
