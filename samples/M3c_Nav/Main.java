import onestep.ai.Flow;
import onestep.ai.NavGrid;
import onestep.ai.NavOptions;
import onestep.ai.Path;
import onestep.ai.PathAgent;
import onestep.ai.PathFollower;
import onestep.ai.PathOptions;
import onestep.ai.PathResult;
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
import onestep.math.Color;
import onestep.math.Vec3;
import onestep.world.BlockType;
import onestep.world.Grid;
import onestep.world.World;

import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicInteger;

/** M3c navigation sample: A* paths, smoothing, re-path, flow fields and a waypoint follower. */
public class Main {
    private static final Texture BRICKS = Assets.texture("tiles/bricks/diffuse.png");
    private static final BlockType FLOOR = BlockType.create("m3c_nav_floor")
            .texture(BRICKS).register();
    private static final BlockType WALL = BlockType.create("m3c_nav_wall")
            .texture(BRICKS).tint(Color.rgb(0.5f, 0.55f, 0.65f)).register();
    private static final Color PATH_COLOR = Color.rgb(0.2f, 0.95f, 0.65f);
    private static final Color FLOW_COLOR = Color.rgb(0.35f, 0.7f, 1f);

    private static final class Marker implements PathAgent {
        private final Vec3 pos = new Vec3();
        Marker(Vec3 start) { pos.set(start); }
        @Override public Vec3 position() { return pos; }
        @Override public void position(Vec3 p) { pos.set(p); }
    }

    public static void main(String[] args) {
        Config cfg = Config.defaults()
                .title("OneStep M3c - Navigation")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .uploadBudgetMB(8);
        Game game = Game.create(cfg);

        AutoCloseable scope = Resources.scope();
        Font font = Assets.font(findFont(), 18f);
        Resources.track(font);
        Debug.showLights(true);
        Debug.overlay(true);
        Debug.category("m3c.nav").enabled(true);

        World world = World.create(24 * Grid.VOXELS_PER_UNIT, 8 * Grid.VOXELS_PER_UNIT,
                24 * Grid.VOXELS_PER_UNIT);
        world.fillFloor(FLOOR, 0, 0, 20 * 64, 20 * 64, 0);
        for (int z = 4; z < 16; z++) {
            if (z >= 8 && z <= 10) continue;
            for (int y = 1; y < 3; y++) world.place(WALL, 10 * 64, y * 64, z * 64);
        }
        world.place(WALL, 14 * 64, 64, 6 * 64); // one-cell climb beside the route

        NavOptions navOptions = NavOptions.defaults()
                .agentRadius(0.35f).agentHeight(1.6f).stepHeight(0.55f)
                .allowDiagonal(true).allowVertical(true).avoidLiquids(true);
        PathOptions query = PathOptions.defaults()
                .smooth(true).partial(false).maxNodes(200_000).heuristicWeight(1f);
        Vec3 start = new Vec3(2.5f, 1.5f, 2.5f);
        Vec3 goal = new Vec3(18.5f, 1.5f, 18.5f);

        NavGrid[] grid = {NavGrid.bake(world, 0.35f, navOptions)};
        PathResult[] result = {Path.find(grid[0], start, goal, query)};
        Vec3[][] points = {result[0].points()};
        Marker agent = new Marker(start);
        PathFollower[] follower = {Path.followWith(result[0], agent, 3f).arriveRadius(0.2f)};
        Flow.build(world, goal);

        Vec3 flowPos = new Vec3();
        Vec3 flowTip = new Vec3();
        AtomicInteger frames = new AtomicInteger();
        boolean autoQuit = Boolean.getBoolean("onestep.sample.autoquit");
        boolean forceResize = Boolean.getBoolean("onestep.sample.forceResize");
        boolean forceF11 = Boolean.getBoolean("onestep.sample.forceF11");
        boolean noHud = Boolean.getBoolean("onestep.sample.noHud");
        int quitFrame = Integer.getInteger("onestep.sample.frames", 160);
        String capturePath = System.getProperty("onestep.sample.capturePath");
        int captureFrame = Integer.getInteger("onestep.sample.captureFrame", 70);

        game.onClose(() -> {
            try { scope.close(); } catch (Exception ignored) { }
            world.shutdownMesher();
        });

        game.loop((frame, dt) -> {
            int f = frames.incrementAndGet();

            // A world edit invalidates the old search; rebake and follow the new route.
            if (f == 50) {
                world.place(WALL, 10 * 64, 64, 9 * 64);
                if (result[0].needsRepath(world)) {
                    grid[0] = NavGrid.bake(world, 0.35f, navOptions);
                    result[0] = Path.find(grid[0], agent.position(), goal, query);
                    points[0] = result[0].points();
                    follower[0] = Path.followWith(result[0], agent, 3f).arriveRadius(0.2f);
                    Flow.build(world, goal);
                    Log.info("M3c_Nav: repath at frame %d status=%s waypoints=%d",
                            f, result[0].status(), result[0].length());
                }
            }
            follower[0].update(dt);

            Debug.begin("m3c.nav");
            Debug.path(points[0], PATH_COLOR);
            Debug.sphere(agent.position(), 0.35f, Color.rgb(1f, 0.8f, 0.25f));
            Debug.light(goal, Color.rgb(0.2f, 0.95f, 0.65f), 0.5f);
            for (int x = 3; x <= 17; x += 4) {
                for (int z = 3; z <= 17; z += 4) {
                    flowPos.set(x + 0.5f, 1.5f, z + 0.5f);
                    Vec3 dir = Flow.query(flowPos);
                    flowTip.set(flowPos.x + dir.x * 0.65f, flowPos.y,
                            flowPos.z + dir.z * 0.65f);
                    Debug.line(flowPos, flowTip, FLOW_COLOR, 0.05f);
                }
            }
            Debug.end("m3c.nav");

            if (capturePath != null && f == captureFrame) game.renderer().captureNextFrame(capturePath);
            if (forceResize && f == 40) game.coreWindow().toggleFullscreen();
            if (forceF11 && f == 80) game.coreWindow().toggleFullscreen();
            if (f == quitFrame) {
                Log.info("M3c_Nav metrics frame=%d status=%s waypoints=%d | %s | %s | %s",
                        f, result[0].status(), result[0].length(), Time.frameMsStats(),
                        Debug.stats(), FrameGpu.instance().stats());
            }
            if (autoQuit && f > quitFrame) { game.quit(); return; }
            if (Input.wasKeyPressed(Input.Key.ESCAPE)) { game.quit(); return; }

            Canvas c = frame.canvas().reset();
            if (noHud) return;
            c.setFont(font).setFontSize(18f).setColor(Color.WHITE)
                    .drawString("M3c navigation - A* / flow field / follower / re-path", 24, 30);
            c.setColor(Color.rgb(0.75f, 0.82f, 0.9f))
                    .drawString("green=path blue=flow | status=" + result[0].status()
                            + " waypoints=" + result[0].length(), 24, 56);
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
                if (Files.exists(java.nio.file.Path.of(candidate))) return candidate;
            } else if (Assets.exists(candidate)) return candidate;
        }
        return candidates[0];
    }
}
