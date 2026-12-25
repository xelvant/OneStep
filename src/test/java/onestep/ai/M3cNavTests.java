package onestep.ai;

import onestep.math.Aabb;
import onestep.math.Vec3;
import onestep.world.BlockType;
import onestep.world.World;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Headless M3c navigation coverage: A-star / Dijkstra parity, steps, corners, async and re-path. */
final class M3cNavTests {
    private static final int UNIT = 64;
    private static final BlockType FLOOR = BlockType.create("m3c_nav_floor")
            .sizeVoxels(UNIT, UNIT, UNIT).solid(true).opaque(true).friction(1f).register();
    private static final BlockType WALL = BlockType.create("m3c_nav_wall")
            .sizeVoxels(UNIT, UNIT, UNIT).solid(true).opaque(true).friction(1f).register();

    private static World floor() {
        World w = World.create(16 * UNIT, 4 * UNIT, 16 * UNIT);
        w.fillFloor(FLOOR, 0, 0, 16 * UNIT - 1, 16 * UNIT - 1, 0);
        return w;
    }

    private static Vec3 at(int x, int y, int z) { return new Vec3(x + 0.5f, y + 0.5f, z + 0.5f); }

    @Test
    void astarMatchesDijkstraAndSmoothingShortensTheChain() {
        World w = floor();
        try {
            NavGrid grid = NavGrid.bake(w, 0.35f, NavOptions.defaults());
            Vec3 start = at(1, 1, 1), goal = at(14, 1, 14);
            PathOptions raw = PathOptions.defaults().smooth(false);
            PathResult path = Path.find(grid, start, goal, raw);
            FlowField flow = FlowField.build(grid, goal);

            assertEquals(PathResult.Status.OK, path.status());
            assertTrue(path.length() > 2);
            assertTrue(flow.reachable(start));
            assertEquals(flow.distance(start), path.cost(), 0.01f,
                    "A* cost must agree with the Dijkstra oracle");

            PathResult smooth = Path.find(grid, start, goal, PathOptions.defaults().smooth(true));
            assertEquals(PathResult.Status.OK, smooth.status());
            assertTrue(smooth.length() < path.length(), "smoothing must remove redundant waypoints");
            assertEquals(path.cost(), smooth.cost(), 0.01f, "smoothing must not change travel cost");
        } finally { w.shutdownMesher(); }
    }

    @Test
    void flowQueryPointsTowardsTheGoalAndStepsClimbOneCell() {
        World w = floor();
        try {
            NavGrid flat = NavGrid.bake(w);
            Vec3 start = at(2, 1, 2), goal = at(12, 1, 12);
            FlowField flow = FlowField.build(flat, goal);
            Vec3 dir = new Vec3(flow.query(start));
            assertTrue(dir.len() > 0.9f);
            assertTrue(dir.x > 0f && dir.z > 0f);
            Vec3 next = new Vec3(start.x + dir.x * 0.75f, start.y, start.z + dir.z * 0.75f);
            assertTrue(flow.distance(next) < flow.distance(start), "following the flow reduces cost");

            w.place(WALL, 2 * UNIT, 1 * UNIT, 1 * UNIT);
            NavGrid stepped = NavGrid.bake(w);
            assertTrue(stepped.walkable(2, 2, 1), "the raised support has a walkable top");
            PathResult up = Path.find(stepped, at(1, 1, 1), at(2, 2, 1));
            assertEquals(PathResult.Status.OK, up.status(), "vertical step must be reachable");

            PathOptions noVertical = PathOptions.defaults().allowVertical(false);
            PathResult blocked = Path.find(stepped, at(1, 1, 1), at(2, 2, 1), noVertical);
            assertEquals(PathResult.Status.NO_PATH, blocked.status());
        } finally { w.shutdownMesher(); }
    }

    @Test
    void diagonalCornerCuttingIsRejected() {
        World w = floor();
        try {
            // 4x4 sealed room; only the diagonal between (1,1) and (2,2) remains.
            for (int y = 1; y < 4; y++)
                for (int x = 0; x < 4; x++)
                    for (int z = 0; z < 4; z++) {
                        boolean edge = x == 0 || x == 3 || z == 0 || z == 3;
                        boolean blocker = (x == 2 && z == 1) || (x == 1 && z == 2);
                        if (edge || blocker) w.place(WALL, x * UNIT, y * UNIT, z * UNIT);
                    }
            NavGrid grid = NavGrid.bake(w);
            assertTrue(grid.walkable(1, 1, 1));
            assertTrue(grid.walkable(2, 1, 2));
            assertFalse(grid.clear(2, 1, 1));
            assertFalse(grid.clear(1, 1, 2));
            PathResult result = Path.find(grid, at(1, 1, 1), at(2, 1, 2));
            assertEquals(PathResult.Status.NO_PATH, result.status(), "diagonal must not cut a sealed corner");
        } finally { w.shutdownMesher(); }
    }

    @Test
    void worldChangesTriggerRepathAndPartialResults() {
        World w = floor();
        try {
            NavGrid grid = NavGrid.bake(w);
            Vec3 start = at(2, 1, 2), goal = at(12, 1, 12);
            PathResult before = Path.find(grid, start, goal);
            assertEquals(PathResult.Status.OK, before.status());
            assertFalse(before.needsRepath(w));

            for (int y = 1; y < 4; y++)
                for (int z = 0; z < 16; z++) w.place(WALL, 8 * UNIT, y * UNIT, z * UNIT);
            grid.update(new Aabb(7, 0, 0, 9, 4, 16));
            assertTrue(before.needsRepath(w));
            PathResult blocked = Path.find(grid, start, goal,
                    PathOptions.defaults().partial(false));
            assertEquals(PathResult.Status.NO_PATH, blocked.status());

            PathResult partial = Path.find(grid, start, goal,
                    PathOptions.defaults().partial(true).smooth(false));
            assertEquals(PathResult.Status.PARTIAL, partial.status());
            assertTrue(partial.length() > 0);
            assertFalse(partial.needsRepath(w), "partial result must carry the current revision");
        } finally { w.shutdownMesher(); }
    }

    @Test
    void asyncBakeSearchAndFlowCompleteOnWorkers() throws Exception {
        World w = floor();
        try {
            NavGrid grid = NavGrid.bakeAsync(w, 0.35f, NavOptions.defaults()).get(5, TimeUnit.SECONDS);
            assertTrue(grid.walkable(1, 1, 1));
            PathResult path = Path.findAsync(grid, at(1, 1, 1), at(8, 1, 8),
                    PathOptions.defaults()).get(5, TimeUnit.SECONDS);
            assertEquals(PathResult.Status.OK, path.status());
            FlowField flow = FlowField.buildAsync(w, at(8, 1, 8)).get(5, TimeUnit.SECONDS);
            assertTrue(flow.reachable(at(1, 1, 1)));
        } finally { w.shutdownMesher(); }
    }
}
