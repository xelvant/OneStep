package onestep.world;

import java.util.ArrayDeque;

/**
 * Deterministic BFS light solver. The incremental path uses a removal queue (values that
 * must go down) followed by an addition queue (values that may go up). Both settle to the
 * same fixed point as a full recompute because every cell stores the maximum attenuated
 * contribution of its six neighbours plus its own source seed.
 */
final class LightingSolver {
    private static final int[][] DIRS = {
            {1,0,0}, {-1,0,0}, {0,1,0}, {0,-1,0}, {0,0,1}, {0,0,-1}
    };

    private LightingSolver() { }

    /** Immutable CPU snapshot handed to a worker; no World or Chunk escapes. */
    static final class Sources {
        final int sx, sy, sz, total;
        final byte[] opaque;
        final byte[] emit;
        final int[] dirty;
        final LightingField previous;

        Sources(int sx, int sy, int sz, byte[] opaque, byte[] emit, int[] dirty,
                LightingField previous) {
            this.sx = sx; this.sy = sy; this.sz = sz;
            this.total = sx * sy * sz;
            this.opaque = opaque; this.emit = emit; this.dirty = dirty;
            this.previous = previous == null ? new LightingField() : previous;
            this.previous.configure(sx * Grid.VOXELS_PER_UNIT, sy * Grid.VOXELS_PER_UNIT,
                    sz * Grid.VOXELS_PER_UNIT);
        }

        static Sources capture(PlacedBlock[] blocks, LightingField previous, int[] dirty,
                               int sizeVx, int sizeVy, int sizeVz) {
            int sx = Math.max(1, Math.ceilDiv(sizeVx, Grid.VOXELS_PER_UNIT));
            int sy = Math.max(1, Math.ceilDiv(sizeVy, Grid.VOXELS_PER_UNIT));
            int sz = Math.max(1, Math.ceilDiv(sizeVz, Grid.VOXELS_PER_UNIT));
            byte[] opaque = new byte[sx * sy * sz];
            byte[] emit = new byte[sx * sy * sz];
            for (PlacedBlock b : blocks) {
                VoxelBox[] shapes = b.type.shapeBoxes(b.rotation());
                if (shapes == null) continue;
                int level = Math.min(15, Math.max(0, b.type.lightLevel()));
                for (VoxelBox s : shapes) {
                    int cx = Math.floorDiv(s.x + b.vx, Grid.VOXELS_PER_UNIT);
                    int cy = Math.floorDiv(s.y + b.vy, Grid.VOXELS_PER_UNIT);
                    int cz = Math.floorDiv(s.z + b.vz, Grid.VOXELS_PER_UNIT);
                    if (level > 0) {
                        int i = index(cx, cy, cz, sx, sy, sz);
                        if (i >= 0 && (emit[i] & 0xFF) < level) emit[i] = (byte) level;
                    }
                    if (isFullOpaqueCell(b, s)) {
                        int i = index(cx, cy, cz, sx, sy, sz);
                        if (i >= 0) opaque[i] = 1;
                    }
                }
            }
            previous.forEachManualLight((x, y, z, level) -> {
                int i = index(x, y, z, sx, sy, sz);
                if (i >= 0 && (emit[i] & 0xFF) < level) emit[i] = (byte) level;
            });
            int[] work = dirty == null || dirty.length == 0 || dirty.length > opaque.length / 4
                    ? null : dirty;
            return new Sources(sx, sy, sz, opaque, emit, work, previous);
        }

        private static boolean isFullOpaqueCell(PlacedBlock b, VoxelBox s) {
            return b.type.opaque() && !b.type.liquid()
                    && s.sx == Grid.VOXELS_PER_UNIT && s.sy == Grid.VOXELS_PER_UNIT
                    && s.sz == Grid.VOXELS_PER_UNIT
                    && (b.vx + s.x) % Grid.VOXELS_PER_UNIT == 0
                    && (b.vy + s.y) % Grid.VOXELS_PER_UNIT == 0
                    && (b.vz + s.z) % Grid.VOXELS_PER_UNIT == 0;
        }
    }

    static LightingField solve(Sources s) {
        byte[] sky = new byte[s.total];
        byte[] block = new byte[s.total];
        for (int i = 0; i < s.total; i++) {
            int v = s.previous.packed(x(i, s.sx, s.sy), y(i, s.sx, s.sy), z(i, s.sx, s.sy));
            sky[i] = (byte) (v & 0x0F);
            block[i] = (byte) ((v >> 4) & 0x0F);
        }
        int[] dirty = s.dirty;
        if (dirty == null) {
            dirty = new int[s.total];
            for (int i = 0; i < s.total; i++) dirty[i] = i;
        }
        relaxSky(s, sky, dirty);
        relaxBlock(s, block, dirty);

        LightingField out = new LightingField();
        out.configure(s.sx * Grid.VOXELS_PER_UNIT, s.sy * Grid.VOXELS_PER_UNIT,
                s.sz * Grid.VOXELS_PER_UNIT);
        for (int i = 0; i < s.total; i++) {
            int v = (block[i] << 4) | sky[i];
            if (v != 0) out.set(x(i, s.sx, s.sy), y(i, s.sx, s.sy), z(i, s.sx, s.sy),
                    sky[i] & 0x0F, block[i] & 0x0F);
        }
        out.manualBlock.putAll(s.previous.manualBlock);
        out.compactShared();
        return out;
    }

    // ------------------------------------------------------------------ sky

    private static void relaxSky(Sources s, byte[] sky, int[] dirty) {
        ArrayDeque<Integer> removeQ = new ArrayDeque<>();
        ArrayDeque<Integer> addQ = new ArrayDeque<>();
        boolean[] touched = new boolean[s.total];
        for (int i : dirty) {
            int seed = skySeed(s, i);
            if (seed < (sky[i] & 0xFF)) {
                sky[i] = (byte) seed;
                removeQ.add(i);
                touched[i] = true;
                enqueueNeighbours(s, i, removeQ, null, null);
            } else if (seed > (sky[i] & 0xFF)) {
                sky[i] = (byte) seed;
                addQ.add(i);
            } else {
                addQ.add(i);
            }
        }
        while (!removeQ.isEmpty()) {
            int i = removeQ.poll();
            int[] ns = neighbours(s, i);
            for (int n : ns) {
                if (n < 0 || s.opaque[n] != 0) continue;
                int best = bestSky(s, sky, n);
                if (best < (sky[n] & 0xFF)) {
                    sky[n] = (byte) best;
                    touched[n] = true;
                    removeQ.add(n);
                    enqueueNeighbours(s, n, removeQ, null, null);
                }
            }
        }
        // Cells lowered by the removal wave may have another valid path back up.
        for (int i = 0; i < s.total; i++) {
            if (touched[i] || s.opaque[i] == 0) addQ.add(i);
        }
        while (!addQ.isEmpty()) {
            int i = addQ.poll();
            if (s.opaque[i] != 0) continue;
            int[] ns = neighbours(s, i);
            for (int n : ns) {
                if (n < 0 || s.opaque[n] != 0) continue;
                int best = bestSky(s, sky, n);
                if (best > (sky[n] & 0xFF)) {
                    sky[n] = (byte) best;
                    addQ.add(n);
                }
            }
        }
    }

    private static int skySeed(Sources s, int i) {
        return s.opaque[i] != 0 ? 0 : (y(i, s.sx, s.sy) == s.sy - 1 ? 15 : 0);
    }

    private static int bestSky(Sources s, byte[] sky, int i) {
        if (s.opaque[i] != 0) return 0;
        int best = skySeed(s, i);
        int iy = y(i, s.sx, s.sy);
        int[] ns = neighbours(s, i);
        for (int n : ns) {
            if (n < 0 || s.opaque[n] != 0) continue;
            // Moving down from the neighbour preserves full sky brightness.
            int candidate = (sky[n] & 0xFF) - (iy < y(n, s.sx, s.sy) ? 0 : 1);
            if (candidate > best) best = candidate;
        }
        return Math.max(0, Math.min(15, best));
    }

    // ---------------------------------------------------------------- block

    private static void relaxBlock(Sources s, byte[] block, int[] dirty) {
        ArrayDeque<Integer> removeQ = new ArrayDeque<>();
        ArrayDeque<Integer> addQ = new ArrayDeque<>();
        boolean[] touched = new boolean[s.total];
        for (int i : dirty) {
            int seed = s.emit[i] & 0xFF;
            if (seed < (block[i] & 0xFF)) {
                block[i] = (byte) seed;
                removeQ.add(i);
                touched[i] = true;
                enqueueNeighbours(s, i, removeQ, null, null);
            } else if (seed > (block[i] & 0xFF)) {
                block[i] = (byte) seed;
                addQ.add(i);
            } else {
                addQ.add(i);
            }
        }
        while (!removeQ.isEmpty()) {
            int i = removeQ.poll();
            int[] ns = neighbours(s, i);
            for (int n : ns) {
                if (n < 0 || s.opaque[n] != 0) continue;
                int best = bestBlock(s, block, n);
                if (best < (block[n] & 0xFF)) {
                    block[n] = (byte) best;
                    touched[n] = true;
                    removeQ.add(n);
                    enqueueNeighbours(s, n, removeQ, null, null);
                }
            }
        }
        for (int i = 0; i < s.total; i++) {
            if (touched[i] || s.opaque[i] == 0) addQ.add(i);
        }
        while (!addQ.isEmpty()) {
            int i = addQ.poll();
            if (s.opaque[i] != 0) continue;
            int[] ns = neighbours(s, i);
            for (int n : ns) {
                if (n < 0 || s.opaque[n] != 0) continue;
                int best = bestBlock(s, block, n);
                if (best > (block[n] & 0xFF)) {
                    block[n] = (byte) best;
                    addQ.add(n);
                }
            }
        }
    }

    private static int bestBlock(Sources s, byte[] block, int i) {
        int best = s.emit[i] & 0xFF;
        if (s.opaque[i] != 0) return best;
        int[] ns = neighbours(s, i);
        for (int n : ns) {
            if (n < 0) continue;
            int candidate = (block[n] & 0xFF) - 1;
            if (candidate > best) best = candidate;
        }
        return Math.max(0, Math.min(15, best));
    }

    // ---------------------------------------------------------------- helpers

    private static void enqueueNeighbours(Sources s, int i, ArrayDeque<Integer> q,
                                          ArrayDeque<Integer> unused, boolean[] flag) {
        for (int n : neighbours(s, i)) if (n >= 0) q.add(n);
    }

    private static int[] neighbours(Sources s, int i) {
        int x = x(i, s.sx, s.sy), y = y(i, s.sx, s.sy), z = z(i, s.sx, s.sy);
        int[] out = new int[6];
        for (int d = 0; d < DIRS.length; d++) {
            out[d] = index(x + DIRS[d][0], y + DIRS[d][1], z + DIRS[d][2], s.sx, s.sy, s.sz);
        }
        return out;
    }

    private static int x(int i, int sx, int sy) { return i % sx; }
    private static int y(int i, int sx, int sy) { return (i / sx) % sy; }
    private static int z(int i, int sx, int sy) { return i / (sx * sy); }

    private static int floorDiv(int a, int b) { return Math.floorDiv(a, b); }

    static int index(int x, int y, int z, int sx, int sy, int sz) {
        if (x < 0 || y < 0 || z < 0 || x >= sx || y >= sy || z >= sz) return -1;
        // Must match x/y/z decoding in solve(): x is fastest, then y, then z.
        return (z * sy + y) * sx + x;
    }
}
