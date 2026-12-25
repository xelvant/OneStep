package onestep.ai;

import onestep.ai.internal.IntHeap;
import onestep.ai.internal.NavWorkers;
import onestep.math.Vec3;
import onestep.world.World;

import java.util.concurrent.Future;

/** A* path search over a {@link NavGrid}, with smoothing, async jobs and a small follower. */
public final class Path {
    private final PathResult result;

    private Path(PathResult result) { this.result = result; }

    public static PathResult find(World world, Vec3 start, Vec3 goal) {
        return find(world, start, goal, PathOptions.defaults());
    }

    public static PathResult find(World world, Vec3 start, Vec3 goal, PathOptions options) {
        return find(NavGrid.bake(world), start, goal, options);
    }

    public static PathResult find(NavGrid grid, Vec3 start, Vec3 goal) {
        return find(grid, start, goal, PathOptions.defaults());
    }

    public static PathResult find(NavGrid grid, Vec3 start, Vec3 goal, PathOptions options) {
        long t0 = System.nanoTime();
        PathOptions opts = options == null ? PathOptions.defaults() : options.copy();
        if (grid == null || start == null || goal == null) {
            return failed(PathResult.Status.FAILED, 0, 0, t0);
        }
        int[] sc = new int[3], gc = new int[3];
        if (!grid.cellOf(start, sc) || !grid.cellOf(goal, gc)
                || !grid.walkable(sc[0], sc[1], sc[2]) || !grid.walkable(gc[0], gc[1], gc[2])) {
            return failed(PathResult.Status.NO_PATH, 0, 0, t0);
        }
        Workspace ws = Workspace.get(grid.sizeX() * grid.sizeY() * grid.sizeZ());
        int startI = grid.index(sc[0], sc[1], sc[2]);
        int goalI = grid.index(gc[0], gc[1], gc[2]);
        int found = ws.search(grid, startI, sc, gc, goalI, opts);
        int expanded = ws.expanded;
        if (found < 0) {
            if (!opts.partial() || ws.best < 0) {
                return failed(PathResult.Status.NO_PATH, expanded, grid.worldRevision(), t0);
            }
            found = ws.best;
        }
        int[] chain = ws.chain(found);
        Vec3[] points = new Vec3[chain.length];
        float cost = ws.g[found];
        for (int i = 0; i < chain.length; i++) {
            int n = chain[chain.length - 1 - i];
            int x = n % grid.sizeX();
            int z = (n / grid.sizeX()) % grid.sizeZ();
            int y = n / (grid.sizeX() * grid.sizeZ());
            points[i] = grid.center(x, y, z);
        }
        if (opts.smooth()) points = smooth(grid, points);
        PathResult.Status status = found == goalI ? PathResult.Status.OK : PathResult.Status.PARTIAL;
        return new PathResult(status, points, cost, expanded,
                grid.worldRevision(), (System.nanoTime() - t0) / 1_000_000L);
    }

    public static Future<PathResult> findAsync(World world, Vec3 start, Vec3 goal, PathOptions options) {
        NavGrid grid = NavGrid.bake(world, options == null ? 0.35f : 0.35f);
        Vec3 a = new Vec3(start), b = new Vec3(goal);
        PathOptions opts = options == null ? PathOptions.defaults() : options.copy();
        return NavWorkers.pool().submit(() -> find(grid, a, b, opts));
    }

    public static Future<PathResult> findAsync(NavGrid grid, Vec3 start, Vec3 goal, PathOptions options) {
        Vec3 a = new Vec3(start), b = new Vec3(goal);
        PathOptions opts = options == null ? PathOptions.defaults() : options.copy();
        return NavWorkers.pool().submit(() -> find(grid, a, b, opts));
    }

    /** Greedy line-of-sight smoothing: removes waypoints that can be skipped safely. */
    public static Vec3[] smooth(NavGrid grid, Vec3[] points) {
        if (points == null || points.length <= 2) return points == null ? new Vec3[0] : points.clone();
        java.util.ArrayList<Vec3> out = new java.util.ArrayList<>();
        out.add(points[0]);
        int i = 0;
        while (i < points.length - 1) {
            int best = i + 1;
            for (int j = points.length - 1; j > i + 1; j--) {
                if (clearLine(grid, points[i], points[j])) { best = j; break; }
            }
            out.add(points[best]);
            i = best;
        }
        return out.toArray(new Vec3[0]);
    }

    private static boolean clearLine(NavGrid grid, Vec3 a, Vec3 b) {
        float dx = b.x - a.x, dy = b.y - a.y, dz = b.z - a.z;
        float steps = Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz))) * 4f;
        int n = Math.max(1, (int) Math.ceil(steps));
        int px = (int) Math.floor(a.x), py = (int) Math.floor(a.y), pz = (int) Math.floor(a.z);
        if (!grid.walkable(px, py, pz)) return false;
        for (int i = 1; i <= n; i++) {
            float t = i / (float) n;
            int cx = (int) Math.floor(a.x + dx * t);
            int cy = (int) Math.floor(a.y + dy * t);
            int cz = (int) Math.floor(a.z + dz * t);
            if (!grid.walkable(cx, cy, cz)) return false;
            int sx = Integer.signum(cx - px), sy = Integer.signum(cy - py), sz = Integer.signum(cz - pz);
            boolean diag = sx != 0 && sz != 0;
            if (diag && sy == 0 && (!grid.clear(cx, py, pz) || !grid.clear(px, py, cz))) return false;
            if (diag && sy != 0 && !grid.clear(cx, py, pz) && !grid.clear(px, cy, pz)) return false;
            px = cx; py = cy; pz = cz;
        }
        return true;
    }

    private static PathResult failed(PathResult.Status status, int expanded, long revision, long t0) {
        return new PathResult(status, new Vec3[0], 0f, expanded, revision,
                (System.nanoTime() - t0) / 1_000_000L);
    }

    public PathResult result() { return result; }
    public Vec3[] points() { return result.points(); }
    public int length() { return result.length(); }
    public float cost() { return result.cost(); }

    /** Smooths waypoints using the current world's baked grid. */
    public static Vec3[] smooth(Vec3[] points) {
        World world = World.current();
        return smooth(world == null ? null : NavGrid.bake(world), points);
    }

    /** Static spelling matching {@code Path.followWith(entity, speed)} in the API contract. */
    public static PathFollower followWith(PathResult result, Object entity, float speed) {
        return new PathFollower(result, entity, speed);
    }

    /** Moves an entity along this path. Supports {@link PathAgent} and CharacterController. */
    public PathFollower followWith(Object entity, float speed) {
        return new PathFollower(result, entity, speed);
    }

    // ------------------------------------------------------------- workspace

    private static final class Workspace {
        private static final ThreadLocal<Workspace> LOCAL = ThreadLocal.withInitial(Workspace::new);
        private final IntHeap open = new IntHeap();
        private int[] seen = new int[0], closed = new int[0], parent = new int[0];
        private float[] g = new float[0], f = new float[0];
        private int stamp, expanded, best;
        private float bestH;

        static Workspace get(int nodes) {
            Workspace ws = LOCAL.get();
            ws.ensure(nodes);
            return ws;
        }

        void ensure(int n) {
            if (seen.length >= n) return;
            seen = new int[n]; closed = new int[n]; parent = new int[n];
            g = new float[n]; f = new float[n];
        }

        int search(NavGrid grid, int startI, int[] start, int[] goal, int goalI, PathOptions opts) {
            stamp++;
            expanded = 0; best = -1; bestH = Float.MAX_VALUE;
            open.clear();
            seen[startI] = stamp;
            g[startI] = 0f; parent[startI] = -1;
            open.push(startI, heuristic(start, goal, opts.heuristicWeight()));
            byte[] walk = grid.walkableArray();
            byte[] clear = grid.clearArray();
            float[] terrain = grid.costArray();
            int sx = grid.sizeX(), sy = grid.sizeY(), sz = grid.sizeZ();
            while (!open.isEmpty() && expanded < opts.maxNodes()) {
                int node = open.pop();
                if (closed[node] == stamp) continue;
                closed[node] = stamp;
                expanded++;
                if (node == goalI) return node;
                int x = node % sx;
                int z = (node / sx) % sz;
                int y = node / (sx * sz);
                int[] cell = {x, y, z};
                float h = heuristic(cell, goal, opts.heuristicWeight());
                if (h < bestH) { bestH = h; best = node; }
                if (g[node] > opts.maxCost()) continue;
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        for (int dx = -1; dx <= 1; dx++) {
                            if (dx == 0 && dy == 0 && dz == 0) continue;
                            boolean diag = dx != 0 && dz != 0;
                            if (diag && !opts.allowDiagonal()) continue;
                            if (dy != 0 && !opts.allowVertical()) continue;
                            int nx = x + dx, ny = y + dy, nz = z + dz;
                            if (!grid.inBounds(nx, ny, nz)) continue;
                            int ni = grid.index(nx, ny, nz);
                            if (walk[ni] == 0 || closed[ni] == stamp) continue;
                            int sideA = grid.index(nx, y, z);
                            int sideHorizontal = grid.index(x, y, nz);
                            int sideVertical = grid.index(x, ny, z);
                            if (diag && dy == 0
                                    && (clear[sideA] == 0 || clear[sideHorizontal] == 0)) continue;
                            // A step up/down may cut diagonally only when one side face is clear.
                            if (diag && dy != 0 && clear[sideA] == 0 && clear[sideVertical] == 0) continue;
                            float step = (dy != 0 ? (diag ? 1.91421356f : 1.5f)
                                    : (diag ? 1.41421356f : 1f)) * terrain[ni];
                            float ng = g[node] + step;
                            if (seen[ni] != stamp || ng < g[ni]) {
                                seen[ni] = stamp;
                                g[ni] = ng; parent[ni] = node;
                                int[] next = {nx, ny, nz};
                                open.push(ni, ng + heuristic(next, goal, opts.heuristicWeight()));
                            }
                        }
                    }
                }
            }
            return -1;
        }

        int[] chain(int node) {
            int count = 0;
            for (int n = node; n >= 0 && count < parent.length; n = parent[n]) count++;
            int[] out = new int[count];
            int n = node;
            for (int i = 0; i < count; i++) { out[i] = n; n = parent[n]; }
            return out;
        }

        private static float heuristic(int[] a, int[] b, float weight) {
            int dx = Math.abs(a[0] - b[0]), dy = Math.abs(a[1] - b[1]), dz = Math.abs(a[2] - b[2]);
            int diag = Math.min(dx, dz);
            float h = (dx + dz - 2 * diag) + 1.41421356f * diag + 1.5f * dy;
            return h * weight;
        }
    }
}
