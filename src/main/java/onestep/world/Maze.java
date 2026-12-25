package onestep.world;

import onestep.core.GameException;
import onestep.math.Random;
import onestep.math.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * Deterministic maze carved with a seeded DFS spanning tree.
 *
 * <p>The grid is {@code 2*w+1} by {@code 2*h+1}: odd/odd coordinates are cells and the
 * coordinates between them are walls. The initial maze is a perfect spanning tree, so every
 * cell is reachable and there are no loops. {@link #loops(float)} and
 * {@link #removeDeadEnds(float)} only <em>open</em> walls, therefore they preserve connectivity.
 * All choices use position/seed hashes, never a shared stateful Random.
 */
public final class Maze {
    /** Optional bag of post-processing probabilities. */
    public static final class MazeOptions {
        private float loops, removeDeadEnds;
        public static MazeOptions create() { return new MazeOptions(); }
        public MazeOptions loops(float p) { loops = clamp01(p); return this; }
        public MazeOptions removeDeadEnds(float p) { removeDeadEnds = clamp01(p); return this; }
        public float loops() { return loops; }
        public float removeDeadEnds() { return removeDeadEnds; }
    }

    private static final int[][] DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final long LOOP_SALT = 0x4C4F4F5053414C54L;
    private static final long DEAD_END_SALT = 0x44454144454E4453L;

    private final int w, h;
    private final boolean[][] walls;
    private final long seed;
    private float loops, deadEnds;

    private Maze(int w, int h, long seed) {
        if (w <= 0 || h <= 0) throw new GameException("Maze size must be positive: " + w + "x" + h);
        this.w = w; this.h = h; this.seed = seed;
        walls = new boolean[2 * w + 1][2 * h + 1];
        for (int x = 0; x < walls.length; x++)
            for (int y = 0; y < walls[x].length; y++) walls[x][y] = true;
        carveTree();
    }

    public static Maze generate(int w, int h, long seed) { return new Maze(w, h, seed); }

    public static Maze generate(int w, int h, long seed, MazeOptions options) {
        Maze m = generate(w, h, seed);
        if (options != null) {
            if (options.loops() > 0f) m.loops(options.loops());
            if (options.removeDeadEnds() > 0f) m.removeDeadEnds(options.removeDeadEnds());
        }
        return m;
    }

    public static Maze generate(int w, int h, long seed, float loops, float removeDeadEnds) {
        return generate(w, h, seed, MazeOptions.create().loops(loops).removeDeadEnds(removeDeadEnds));
    }

    public int width() { return w; }
    public int height() { return h; }
    public int gridWidth() { return walls.length; }
    public int gridHeight() { return walls[0].length; }

    /** Defensive copy of the wall/occupancy grid (true = wall). */
    public boolean[][] walls() {
        boolean[][] copy = new boolean[walls.length][];
        for (int i = 0; i < walls.length; i++) copy[i] = walls[i].clone();
        return copy;
    }

    /** Open-cell occupancy (true = carved cell), indexed [cellX][cellY]. */
    public boolean[][] cells() {
        boolean[][] cells = new boolean[w][h];
        for (int x = 0; x < w; x++) for (int y = 0; y < h; y++) cells[x][y] = open(x, y);
        return cells;
    }

    /** Alias for {@link #cells()}. */
    public boolean[][] occupancy() { return cells(); }

    public boolean wall(int gx, int gy) {
        return gx < 0 || gy < 0 || gx >= walls.length || gy >= walls[0].length || walls[gx][gy];
    }

    public boolean open(int cellX, int cellY) {
        return cellX >= 0 && cellY >= 0 && cellX < w && cellY < h && !walls[2 * cellX + 1][2 * cellY + 1];
    }

    /** Adds extra passages between neighbouring cells with the given probability. */
    public Maze loops(float probability) {
        float p = clamp01(probability);
        for (int gx = 1; gx < 2 * w; gx++) {
            for (int gy = 1; gy < 2 * h; gy++) {
                if (((gx & 1) == (gy & 1)) || !walls[gx][gy]) continue;
                if (rand01(gx, gy, 0, seed ^ LOOP_SALT) >= p) continue;
                int[] a = cellLeftOrAbove(gx, gy);
                int[] b = cellRightOrBelow(gx, gy);
                if (a == null || b == null || !open(a[0], a[1]) || !open(b[0], b[1])) continue;
                walls[gx][gy] = false;
            }
        }
        loops = p;
        return this;
    }

    /** Opens one extra wall at eligible dead ends, keeping the maze connected. */
    public Maze removeDeadEnds(float probability) {
        float p = clamp01(probability);
        for (int cx = 0; cx < w; cx++) {
            for (int cy = 0; cy < h; cy++) {
                if (!open(cx, cy) || openNeighborCount(cx, cy) != 1) continue;
                if (rand01(cx, cy, 1, seed ^ DEAD_END_SALT) >= p) continue;
                List<int[]> candidates = new ArrayList<>(4);
                for (int[] d : DIRS) {
                    int nx = cx + d[0], ny = cy + d[1];
                    if (nx >= 0 && ny >= 0 && nx < w && ny < h && wall(2 * cx + 1 + d[0], 2 * cy + 1 + d[1])) {
                        candidates.add(new int[]{nx, ny, 2 * cx + 1 + d[0], 2 * cy + 1 + d[1]});
                    }
                }
                if (candidates.isEmpty()) continue;
                int pick = Math.floorMod(Random.hash(cx, cy, 3, seed ^ DEAD_END_SALT), candidates.size());
                int[] c = candidates.get(pick);
                walls[c[2]][c[3]] = false;
            }
        }
        deadEnds = p;
        return this;
    }

    public float loops() { return loops; }
    public float deadEndRemoval() { return deadEnds; }

    /** True only when the cell has a single open neighbour. */
    public boolean isDeadEnd(int cx, int cy) { return open(cx, cy) && openNeighborCount(cx, cy) == 1; }

    /**
     * Builds the maze into {@code world}. One grid cell maps to one block step (64 voxels for
     * normal blocks); x/z are horizontal and y is the supplied origin height.
     */
    public void build(World world, BlockType wall, BlockType floor, Vec3 originVoxels) {
        build(world, wall, floor, originVoxels, Grid.VOXELS_PER_UNIT);
    }

    public void build(World world, BlockType wall, BlockType floor, Vec3 originVoxels, int voxelStep) {
        if (world == null || originVoxels == null) throw new GameException("Maze.build requires a world and origin");
        if (voxelStep <= 0) throw new GameException("Maze voxel step must be positive");
        int ox = Math.round(originVoxels.x), oy = Math.round(originVoxels.y), oz = Math.round(originVoxels.z);
        for (int gx = 0; gx < walls.length; gx++) {
            for (int gy = 0; gy < walls[gx].length; gy++) {
                BlockType type = walls[gx][gy] ? wall : floor;
                if (type == null || type == BlockType.AIR) continue;
                world.place(type, ox + gx * voxelStep, oy, oz + gy * voxelStep);
            }
        }
    }

    // ---------------------------------------------------------------- internals

    private void carveTree() {
        boolean[][] visited = new boolean[w][h];
        ArrayList<int[]> stack = new ArrayList<>();
        visited[0][0] = true;
        walls[1][1] = false;
        stack.add(new int[]{0, 0});
        int step = 0;
        while (!stack.isEmpty()) {
            int[] cur = stack.get(stack.size() - 1);
            List<int[]> candidates = new ArrayList<>(4);
            for (int[] d : DIRS) {
                int nx = cur[0] + d[0], ny = cur[1] + d[1];
                if (nx >= 0 && ny >= 0 && nx < w && ny < h && !visited[nx][ny]) candidates.add(d);
            }
            if (candidates.isEmpty()) { stack.remove(stack.size() - 1); continue; }
            int pick = Math.floorMod(Random.hash(cur[0], cur[1], step++, seed), candidates.size());
            int[] d = candidates.get(pick);
            int nx = cur[0] + d[0], ny = cur[1] + d[1];
            walls[2 * cur[0] + 1 + d[0]][2 * cur[1] + 1 + d[1]] = false;
            walls[2 * nx + 1][2 * ny + 1] = false;
            visited[nx][ny] = true;
            stack.add(new int[]{nx, ny});
        }
    }

    private int openNeighborCount(int cx, int cy) {
        int n = 0;
        for (int[] d : DIRS) if (open(cx + d[0], cy + d[1])) n++;
        return n;
    }

    private static int[] cellLeftOrAbove(int gx, int gy) {
        if ((gx & 1) == 1) return new int[]{(gx - 1) / 2, gy / 2 - 1};
        return new int[]{gx / 2 - 1, (gy - 1) / 2};
    }

    private static int[] cellRightOrBelow(int gx, int gy) {
        if ((gx & 1) == 1) return new int[]{(gx - 1) / 2, gy / 2};
        return new int[]{gx / 2, (gy - 1) / 2};
    }

    private static float rand01(int x, int y, int z, long seed) {
        return (Random.hash(x, y, z, seed) & 0x7fffffff) / (float) Integer.MAX_VALUE;
    }

    private static float clamp01(float v) {
        if (Float.isNaN(v)) return 0f;
        return v < 0f ? 0f : v > 1f ? 1f : v;
    }

    @Override public String toString() { return "Maze(" + w + "x" + h + ", seed=" + seed + ")"; }
}
