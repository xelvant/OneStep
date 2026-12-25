import onestep.assets.Assets;
import onestep.assets.Font;
import onestep.core.Config;
import onestep.core.Game;
import onestep.core.Input;
import onestep.core.Log;
import onestep.core.Resources;
import onestep.core.Time;
import onestep.internal.gpu.FrameGpu;
import onestep.math.Aabb;
import onestep.math.Color;
import onestep.math.Vec2;
import onestep.math.Vec3;
import onestep.physics.CharacterController;
import onestep.physics.Collider;
import onestep.world.Biome;
import onestep.world.BlockState;
import onestep.world.BlockType;
import onestep.world.Grid;
import onestep.world.Maze;
import onestep.world.RayHit;
import onestep.world.Structure;
import onestep.world.World;
import onestep.world.WorldGen;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/** M3b generated sample: streamed terrain, caves/ores/water, a scattered structure and a maze. */
public class Main {
    private static final long SEED = 0x4d33625L;
    private static final float START_Y = 8f;
    private static final String TEX = "tiles/bricks/diffuse.png";
    private static final BlockType STONE = BlockType.create("gen_stone")
            .size(1f, 1f, 1f).texture(Assets.texture(TEX)).register();
    private static final BlockType DIRT = BlockType.create("gen_dirt")
            .size(1f, 1f, 1f).texture(Assets.texture(TEX)).tint(Color.rgb(0.65f, 0.48f, 0.32f)).register();
    private static final BlockType GRASS = BlockType.create("gen_grass")
            .size(1f, 1f, 1f).texture(Assets.texture(TEX)).tint(Color.rgb(0.35f, 0.75f, 0.35f)).register();
    private static final BlockType SAND = BlockType.create("gen_sand")
            .size(1f, 1f, 1f).texture(Assets.texture(TEX)).tint(Color.rgb(0.92f, 0.84f, 0.55f)).register();
    private static final BlockType ORE = BlockType.create("gen_ore")
            .size(1f, 1f, 1f).texture(Assets.texture(TEX)).tint(Color.rgb(1f, 0.85f, 0.2f)).register();
    private static final BlockType WATER = BlockType.create("gen_water")
            .size(1f, 1f, 1f).texture(Assets.texture(TEX)).tint(Color.rgb(0.3f, 0.55f, 1f))
            .solid(false).opaque(false).transparent(true).liquid(true).register();
    private static final BlockType MARK = BlockType.create("gen_marker")
            .size(1f, 1f, 1f).texture(Assets.texture(TEX)).tint(Color.rgb(0.3f, 1f, 1f)).register();
    private static final Path SAVE_DIR = Path.of("build", "m3b", "generated-world");

    public static void main(String[] args) {
        Config cfg = Config.defaults()
                .title("OneStep M3b - Generated / streamed world")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .uploadBudgetMB(8);
        Game game = Game.create(cfg);

        AutoCloseable scope = Resources.scope();
        Font font = Assets.font(findFont(), 18f);
        Resources.track(font);

        Structure hut = Structure.create("gen_hut")
                .fill(STONE, new Vec3(0, 0, 0), new Vec3(3 * 64, 64, 3 * 64))
                .fill(STONE, new Vec3(0, 64, 3 * 64), new Vec3(3 * 64, 3 * 64, 3 * 64))
                .fill(STONE, new Vec3(0, 64, 0), new Vec3(0, 3 * 64, 3 * 64))
                .fill(STONE, new Vec3(3 * 64, 64, 0), new Vec3(3 * 64, 3 * 64, 3 * 64))
                .block(MARK, new Vec3(64, 2 * 64, 64))
                .door(new Vec3(64, 64, 0), 4, MARK);
        hut.connector("front", new Vec3(64, 64, 0), 4);

        Biome meadow = Biome.create("meadow")
                .blocks(GRASS, DIRT, STONE).heightScale(96f).heightOffset(384f)
                .noiseScale(1f / 1024f);
        Biome dunes = Biome.create("dunes")
                .blocks(SAND, SAND, STONE).heightScale(64f).heightOffset(352f)
                .noiseScale(1f / 1024f);
        WorldGen gen = WorldGen.create(SEED)
                .biome(meadow).biome(dunes)
                .caves(WorldGen.CavesOptions.create().scale(1f / 96f).density(0.35f).maxY(8 * 64))
                .ores(WorldGen.OreOptions.create().type(ORE).frequency(0.018f).clusterSize(3).maxY(7 * 64))
                .water(5 * 64, WATER)
                .structure(hut, 0.45f)
                .decorate((WorldGen.PopContext p) -> p.biome == dunes && (p.x & 255) == 0
                        ? BlockState.of(GRASS) : null);

        World world = World.create(48 * 64, 16 * 64, 48 * 64);
        world.streamFrom(SAVE_DIR, gen);
        world.setChunkLoadRadius(3);
        Vec3 streamCenter = new Vec3(8 * 64, (int) (START_Y * 64f), 8 * 64);
        world.setStreamCenter(streamCenter);

        // A deterministic labyrinth clearing near the starting area.
        world.carve(new Aabb(6 * 64, 5 * 64, 6 * 64, 16 * 64, 9 * 64, 16 * 64));
        Maze maze = Maze.generate(9, 9, SEED ^ 0x4d415a45L).loops(0.08f).removeDeadEnds(0.1f);
        maze.build(world, STONE, DIRT, new Vec3(6 * 64, 5 * 64, 6 * 64));

        CharacterController controller = CharacterController.create(Collider.capsule(0.3f, 1.6f))
                .speed(4.5f).acceleration(40f).stepHeight(0.32f);
        controller.setPosition(8f, START_Y + 2f, 8f);

        World[] worlds = {world};
        AtomicInteger frames = new AtomicInteger();
        RayHit hit = new RayHit();
        Vec2 move = new Vec2();
        int[] minimizeState = {0};
        long[] savedHash = {-1L};
        int[] reloadCheck = {-1};
        boolean[] walk = {true};
        boolean autoQuit = Boolean.getBoolean("onestep.sample.autoquit");
        boolean forceTab = Boolean.getBoolean("onestep.sample.forceTab");
        boolean forceEdit = Boolean.getBoolean("onestep.sample.forceEdit");
        boolean forceSave = Boolean.getBoolean("onestep.sample.forceSave");
        boolean forceLoad = Boolean.getBoolean("onestep.sample.forceLoad");
        boolean forceResize = Boolean.getBoolean("onestep.sample.forceResize");
        boolean forceF11 = Boolean.getBoolean("onestep.sample.forceF11");
        boolean forceMinimize = Boolean.getBoolean("onestep.sample.forceMinimize");
        int quitFrame = Integer.getInteger("onestep.sample.frames", 300);

        game.onClose(() -> {
            try { scope.close(); } catch (Exception ignored) { }
            worlds[0].shutdownMesher();
        });

        game.loop((frame, dt) -> {
            int f = frames.incrementAndGet();
            World w = worlds[0];
            if (f % 60 == 0) Log.info("M3b_Generated stats frame=%d %s | %s | %s",
                    f, Time.frameMsStats(), w.meshStats(), FrameGpu.instance().stats());
            if (autoQuit && f > quitFrame) { game.quit(); return; }
            if (Input.wasKeyPressed(Input.Key.ESCAPE)) { game.quit(); return; }
            if (Input.wasKeyPressed(Input.Key.TAB) || (forceTab && f == 40)) {
                walk[0] = !walk[0];
                Log.info("M3b_Generated: mode=%s", walk[0] ? "walk" : "free-fly");
            }
            if (forceEdit && f == 20) w.place(MARK, 8 * 64, (int) (START_Y * 64f) + 64, 8 * 64);
            if (Input.wasKeyPressed(Input.Key.B)) {
                if (Input.mouseBlock(12f, hit)) {
                    int fx = hit.block.vx + (hit.face == 0 ? 64 : hit.face == 1 ? -64 : 0);
                    int fy = hit.block.vy + (hit.face == 2 ? 64 : hit.face == 3 ? -64 : 0);
                    int fz = hit.block.vz + (hit.face == 4 ? 64 : hit.face == 5 ? -64 : 0);
                    w.place(MARK, fx, fy, fz);
                }
            }
            if (Input.wasKeyPressed(Input.Key.V) && Input.mouseBlock(12f, hit)) {
                w.remove(hit.block.vx, hit.block.vy, hit.block.vz);
            }
            if (Input.wasKeyPressed(Input.Key.F5) || (forceSave && f == 60)) {
                w.save(SAVE_DIR);
                savedHash[0] = w.contentHash();
                Log.info("M3b_Generated: saved %s hash=%s chunks=%d",
                        SAVE_DIR, Long.toHexString(savedHash[0]), w.chunkCount());
            }
            if (Input.wasKeyPressed(Input.Key.F9) || (forceLoad && f == 120)) {
                worlds[0] = World.load(SAVE_DIR);
                worlds[0].streamFrom(SAVE_DIR, gen);
                worlds[0].setChunkLoadRadius(3);
                worlds[0].setStreamCenter(streamCenter);
                reloadCheck[0] = f + 180;
                Log.info("M3b_Generated: load started %s chunks=%d", SAVE_DIR, worlds[0].chunkCount());
            }
            if (reloadCheck[0] > 0 && savedHash[0] != -1L) {
                long hash = worlds[0].contentHash();
                if (hash == savedHash[0] || f >= reloadCheck[0]) {
                    Log.info("M3b_Generated: reload restored hash=%s expected=%s identical=%s chunks=%d",
                            Long.toHexString(hash), Long.toHexString(savedHash[0]),
                            hash == savedHash[0], worlds[0].chunkCount());
                    reloadCheck[0] = -1;
                }
            }
            if (forceResize && f == 140) game.coreWindow().toggleFullscreen();
            if (forceF11 && f == 170) game.coreWindow().toggleFullscreen();
            if (forceMinimize && f == 190 && minimizeState[0] == 0) {
                game.coreWindow().minimize(); minimizeState[0] = 1;
            }
            if (forceMinimize && f == 220 && minimizeState[0] == 1) {
                game.coreWindow().restore(); minimizeState[0] = 2;
            }

            if (walk[0]) {
                float x = (Input.isKeyDown(Input.Key.D) ? 1f : 0f) - (Input.isKeyDown(Input.Key.A) ? 1f : 0f);
                float z = (Input.isKeyDown(Input.Key.W) ? 1f : 0f) - (Input.isKeyDown(Input.Key.S) ? 1f : 0f);
                if (Input.wasKeyPressed(Input.Key.SPACE)) controller.jump();
                move.set(x, z);
                controller.move(move, dt);
                streamCenter.set(controller.position().x * 64f, controller.position().y * 64f,
                        controller.position().z * 64f);
                w.setStreamCenter(streamCenter);
                game.renderer().setCameraPosition(controller.position().x,
                        controller.position().y + 1.6f, controller.position().z);
            }

            canvas(frame, font, w, walk[0], controller.position());
        });

        game.run();
    }

    private static void canvas(onestep.core.Frame frame, Font font, World world, boolean walk, Vec3 pos) {
        onestep.gfx2d.Canvas c = frame.canvas();
        c.reset().setFont(font).setFontSize(18f).setColor(Color.WHITE)
                .drawString("M3b generated - streamed biomes / caves / ores / water / structures", 24, 30);
        c.setColor(Color.rgb(0.75f, 0.82f, 0.9f))
                .drawString("Tab walk/free-fly | WASD move | Space jump (walk) | middle-drag look | B/V edit | F5 save | F9 load | ESC exit", 24, 56);
        c.drawString("mode=" + (walk ? "walk" : "free-fly")
                        + " | pos=" + String.format("%.1f,%.1f,%.1f", pos.x, pos.y, pos.z)
                        + " | blocks=" + world.count() + " | chunks=" + world.chunkCount()
                        + " | history=" + world.history(1000).size(),
                24, 82);
        c.drawString(world.meshStats(), 24, 106);
        c.drawString(FrameGpu.instance().stats(), 24, 130);
        c.drawString(Time.frameMsStats(), 24, 154);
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
