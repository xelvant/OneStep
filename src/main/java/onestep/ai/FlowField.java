package onestep.ai;

import onestep.ai.internal.IntHeap;
import onestep.ai.internal.NavWorkers;
import onestep.math.Vec3;
import onestep.world.World;

import java.util.concurrent.Future;

/**
 * Dijkstra flow field over a {@link NavGrid}. Distances are baked once; {@link #query(Vec3)}
 * is a constant-time direction lookup suitable for many agents sharing one goal.
 */
public final class FlowField {
    private final NavGrid grid;
    private final Vec3 goal;
    private final int goalCell;
    private final float[] dist;
    private final int[] next;
    private final Vec3 scratch = new Vec3();
    private final int[] cellScratch = new int[3];
    private final NavOptions opts;

    private FlowField(NavGrid grid, Vec3 goal) {
        this.grid = grid;
        this.goal = new Vec3(goal);
        this.opts = grid.options();
        this.goalCell = grid.cellOf(goal, cellScratch)
                ? grid.index(cellScratch[0], cellScratch[1], cellScratch[2]) : -1;
        int n = grid.sizeX() * grid.sizeY() * grid.sizeZ();
        this.dist = new float[n];
        this.next = new int[n];
        java.util.Arrays.fill(dist, Float.MAX_VALUE);
        java.util.Arrays.fill(next, -1);
        if (goalCell >= 0) compute();
    }

    public static FlowField build(World world, Vec3 goal) {
        return build(NavGrid.bake(world), goal);
    }

    public static FlowField build(NavGrid grid, Vec3 goal) { return new FlowField(grid, goal); }

    /** Bakes on a worker; the returned future publishes an immutable field. */
    public static Future<FlowField> buildAsync(World world, Vec3 goal) {
        NavGrid grid = NavGrid.bake(world);
        Vec3 g = new Vec3(goal);
        return NavWorkers.pool().submit(() -> new FlowField(grid, g));
    }

    public Vec3 goal() { return new Vec3(goal); }
    public NavGrid grid() { return grid; }

    /** Reuses one vector; copy it if it must survive the next query. */
    public Vec3 query(Vec3 pos) { queryInto(pos, scratch); return scratch; }

    public void queryInto(Vec3 pos, Vec3 out) {
        out.set(0f, 0f, 0f);
        if (!grid.cellOf(pos, cellScratch)) return;
        int i = grid.index(cellScratch[0], cellScratch[1], cellScratch[2]);
        if (i == goalCell || i < 0 || dist[i] == Float.MAX_VALUE) return;
        int n = next[i];
        if (n < 0) return;
        int sx = grid.sizeX(), sz = grid.sizeZ();
        int nx = n % sx, nz = (n / sx) % sz, ny = n / (sx * sz);
        out.set(nx + 0.5f - pos.x, ny + 0.5f - pos.y, nz + 0.5f - pos.z);
        float len = out.len();
        if (len > 1e-6f) out.set(out.x / len, out.y / len, out.z / len);
    }

    public boolean reachable(Vec3 pos) {
        return grid.cellOf(pos, cellScratch)
                && dist[grid.index(cellScratch[0], cellScratch[1], cellScratch[2])] < Float.MAX_VALUE;
    }

    /** Travel cost to the goal, or {@link Float#MAX_VALUE} when unreachable. */
    public float distance(Vec3 pos) {
        return grid.cellOf(pos, cellScratch)
                ? dist[grid.index(cellScratch[0], cellScratch[1], cellScratch[2])] : Float.MAX_VALUE;
    }

    private void compute() {
        IntHeap open = new IntHeap();
        open.push(goalCell, 0f);
        dist[goalCell] = 0f;
        int sx = grid.sizeX(), sy = grid.sizeY(), sz = grid.sizeZ();
        while (!open.isEmpty()) {
            int node = open.pop();
            float d = dist[node];
            int x = node % sx, z = (node / sx) % sz, y = node / (sx * sz);
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        if (dx == 0 && dy == 0 && dz == 0) continue;
                        boolean diag = dx != 0 && dz != 0;
                        if (diag && !opts.allowDiagonal()) continue;
                        if (dy != 0 && !opts.allowVertical()) continue;
                        int nx = x + dx, ny = y + dy, nz = z + dz;
                        if (!grid.walkable(nx, ny, nz)) continue;
                        if (diag && dy == 0
                                && (!grid.clear(nx, y, z) || !grid.clear(x, y, nz))) continue;
                        if (diag && dy != 0
                                && !grid.clear(nx, y, z) && !grid.clear(x, ny, nz)) continue;
                        int ni = grid.index(nx, ny, nz);
                        float base = dy != 0 ? (diag ? 1.91421356f : 1.5f)
                                : (diag ? 1.41421356f : 1f);
                        float step = base * grid.cost(nx, ny, nz);
                        float nd = d + step;
                        if (nd < dist[ni]) {
                            dist[ni] = nd;
                            next[ni] = node;
                            open.push(ni, nd);
                        }
                    }
                }
            }
        }
    }
}
