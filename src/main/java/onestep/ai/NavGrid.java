package onestep.ai;

import onestep.ai.internal.NavWorkers;
import onestep.math.Aabb;
import onestep.math.Vec3;
import onestep.world.BlockType;
import onestep.world.Grid;
import onestep.world.PlacedBlock;
import onestep.world.World;

import java.util.concurrent.Future;

/**
 * Baked 1-unit navigation grid. A cell is walkable when the agent's feet are clear and a
 * support block exists below it. The grid is immutable apart from explicit
 * {@link #update(Aabb)} calls, so path searches can share it across worker threads.
 */
public final class NavGrid {
    /** CPU-only snapshot. No World reference is retained by the worker. */
    static final class Snapshot {
        final int sx, sy, sz;
        final byte[] walkable;
        final byte[] clear;
        final float[] cost;
        final NavOptions options;
        final long worldRevision;

        Snapshot(int sx, int sy, int sz, byte[] walkable, byte[] clear, float[] cost,
                 NavOptions options, long worldRevision) {
            this.sx = sx; this.sy = sy; this.sz = sz;
            this.walkable = walkable; this.clear = clear; this.cost = cost;
            this.options = options; this.worldRevision = worldRevision;
        }
    }

    private final int sx, sy, sz;
    private final byte[] walkable;
    private final byte[] clear;
    private final float[] cost;
    private final NavOptions options;
    private volatile long worldRevision;
    private volatile int version = 1;

    private NavGrid(Snapshot s) {
        this.sx = s.sx; this.sy = s.sy; this.sz = s.sz;
        this.walkable = s.walkable; this.clear = s.clear; this.cost = s.cost;
        this.options = s.options; this.worldRevision = s.worldRevision;
    }

    public static NavGrid bake(World world) { return bake(world, 0.35f, NavOptions.defaults()); }
    public static NavGrid bake(World world, float agentSize) {
        return bake(world, agentSize, NavOptions.defaults().agentRadius(agentSize));
    }
    public static NavGrid bake(World world, float agentSize, NavOptions options) {
        return new NavGrid(capture(world, agentSize, options));
    }

    public static Future<NavGrid> bakeAsync(World world, float agentSize, NavOptions options) {
        Snapshot snapshot = capture(world, agentSize, options);
        return NavWorkers.pool().submit(() -> new NavGrid(snapshot));
    }

    /** Recomputes walkability inside a world-unit AABB and bumps {@link #version()}. */
    public void update(Aabb worldBounds) {
        if (worldBounds == null) return;
        World world = World.current();
        if (world == null) return;
        int x0 = Math.max(0, (int) Math.floor(worldBounds.minX));
        int y0 = Math.max(0, (int) Math.floor(worldBounds.minY));
        int z0 = Math.max(0, (int) Math.floor(worldBounds.minZ));
        int x1 = Math.min(sx - 1, (int) Math.ceil(worldBounds.maxX));
        int y1 = Math.min(sy - 1, (int) Math.ceil(worldBounds.maxY));
        int z1 = Math.min(sz - 1, (int) Math.ceil(worldBounds.maxZ));
        Vec3 p = new Vec3();
        for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) {
            p.set(x + 0.5f, y + 0.5f, z + 0.5f);
            boolean blocked = world.isSolid(p);
            if (!blocked && options.avoidLiquids()) {
                PlacedBlock at = world.at((x << 6) + 32, (y << 6) + 32, (z << 6) + 32);
                blocked = at != null && at.type.liquid();
            }
            boolean ground = world.isSolid(new Vec3(p.x, y - 0.01f, p.z));
            int i = index(x, y, z);
            clear[i] = (byte) (blocked ? 0 : 1);
            walkable[i] = (byte) (!blocked && ground ? 1 : 0);
            cost[i] = terrainCost(world, x, y, z);
        }
        worldRevision = world.revision();
        version++;
    }

    public int sizeX() { return sx; }
    public int sizeY() { return sy; }
    public int sizeZ() { return sz; }
    public int version() { return version; }
    public long worldRevision() { return worldRevision; }
    public NavOptions options() { return options.copy(); }

    public boolean inBounds(int x, int y, int z) {
        return x >= 0 && y >= 0 && z >= 0 && x < sx && y < sy && z < sz;
    }

    public boolean walkable(int x, int y, int z) { return inBounds(x, y, z) && walkable[index(x, y, z)] != 0; }
    /** True when the agent's body fits in this cell, regardless of support below it. */
    public boolean clear(int x, int y, int z) { return inBounds(x, y, z) && clear[index(x, y, z)] != 0; }
    public float cost(int x, int y, int z) { return inBounds(x, y, z) ? cost[index(x, y, z)] : Float.MAX_VALUE; }

    /** Centre of a cell in world units. */
    public Vec3 center(int x, int y, int z) { return new Vec3(x + 0.5f, y + 0.5f, z + 0.5f); }

    /** Nearest walkable cell at or below a world-unit position. */
    public boolean cellOf(Vec3 p, int[] out) {
        int x = (int) Math.floor(p.x), y = (int) Math.floor(p.y), z = (int) Math.floor(p.z);
        if (!inBounds(x, y, z)) {
            x = Math.max(0, Math.min(sx - 1, x));
            y = Math.max(0, Math.min(sy - 1, y));
            z = Math.max(0, Math.min(sz - 1, z));
        }
        for (int yy = y; yy >= Math.max(0, y - 4); yy--) {
            if (walkable(x, yy, z)) { out[0] = x; out[1] = yy; out[2] = z; return true; }
        }
        out[0] = x; out[1] = y; out[2] = z;
        return false;
    }

    public int index(int x, int y, int z) { return (y * sz + z) * sx + x; }

    byte[] walkableArray() { return walkable; }
    byte[] clearArray() { return clear; }
    float[] costArray() { return cost; }

    // ---------------------------------------------------------------- capture

    private static Snapshot capture(World world, float agentSize, NavOptions options) {
        NavOptions opts = (options == null ? NavOptions.defaults() : options.copy())
                .agentRadius(agentSize);
        int sx = Math.max(1, Math.ceilDiv(world.sizeVx(), Grid.VOXELS_PER_UNIT));
        int sy = Math.max(1, Math.ceilDiv(world.sizeVy(), Grid.VOXELS_PER_UNIT));
        int sz = Math.max(1, Math.ceilDiv(world.sizeVz(), Grid.VOXELS_PER_UNIT));
        byte[] walk = new byte[sx * sy * sz];
        byte[] clear = new byte[sx * sy * sz];
        float[] costs = new float[sx * sy * sz];
        Vec3 p = new Vec3();
        float r = opts.agentRadius();
        for (int y = 0; y < sy; y++) for (int z = 0; z < sz; z++) for (int x = 0; x < sx; x++) {
            int i = (y * sz + z) * sx + x;
            p.set(x + 0.5f, y + 0.5f, z + 0.5f);
            boolean blocked = world.isSolid(p) || world.isSolid(new Vec3(p.x - r, p.y, p.z))
                    || world.isSolid(new Vec3(p.x + r, p.y, p.z))
                    || world.isSolid(new Vec3(p.x, p.y, p.z - r))
                    || world.isSolid(new Vec3(p.x, p.y, p.z + r));
            PlacedBlock support = world.at((x << 6) + 32, ((y - 1) << 6) + 32, (z << 6) + 32);
            boolean ground = support != null && support.type.solid();
            if (opts.avoidLiquids() && support != null && support.type.liquid()) blocked = true;
            clear[i] = (byte) (blocked ? 0 : 1);
            walk[i] = (byte) (!blocked && ground ? 1 : 0);
            costs[i] = support == null ? 1f : Math.max(0.25f, Math.min(8f, support.type.friction()));
        }
        return new Snapshot(sx, sy, sz, walk, clear, costs, opts, world.revision());
    }

    private static float terrainCost(World world, int x, int y, int z) {
        PlacedBlock b = world.at((x << 6) + 32, ((y - 1) << 6) + 32, (z << 6) + 32);
        if (b == null || b.type == BlockType.AIR) return 1f;
        return Math.max(0.25f, Math.min(8f, b.type.friction()));
    }
}
