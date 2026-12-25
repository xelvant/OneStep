package onestep.world;

import onestep.math.Aabb;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Immutable set of blocks captured by {@link World#copy(onestep.math.Aabb)}.
 * Coordinates are relative to the minimum voxel corner of the captured bounds, so a
 * clipboard can be pasted at any origin with a Y rotation and an optional axis mirror.
 */
public final class Clipboard {
    /** One captured block. State (including face remap) is already detached. */
    public static final class Entry {
        public final BlockState state;
        public final int rx, ry, rz;
        public final int sx, sy, sz;

        Entry(BlockState state, int rx, int ry, int rz, int sx, int sy, int sz) {
            this.state = state;
            this.rx = rx; this.ry = ry; this.rz = rz;
            this.sx = sx; this.sy = sy; this.sz = sz;
        }

        public BlockState state() { return state; }
        public int rx() { return rx; }
        public int ry() { return ry; }
        public int rz() { return rz; }
        public int sx() { return sx; }
        public int sy() { return sy; }
        public int sz() { return sz; }
    }

    private final ArrayList<Entry> entries = new ArrayList<>();
    private final ArrayList<BlockState> pendingStates = new ArrayList<>();
    private final ArrayList<int[]> pendingCoords = new ArrayList<>();
    private int minX = 0, minY = 0, minZ = 0;
    private int maxX = 0, maxY = 0, maxZ = 0;

    Clipboard() { }

    /** Adds a block using absolute voxel coordinates; finalize with {@link #finish()}. */
    void add(BlockState state, int vx, int vy, int vz, int sx, int sy, int sz) {
        if (state == null) return;
        pendingStates.add(state.copy());
        pendingCoords.add(new int[]{vx, vy, vz, sx, sy, sz});
        if (pendingStates.size() == 1) {
            minX = vx; minY = vy; minZ = vz;
            maxX = vx + sx; maxY = vy + sy; maxZ = vz + sz;
        } else {
            minX = Math.min(minX, vx); minY = Math.min(minY, vy); minZ = Math.min(minZ, vz);
            maxX = Math.max(maxX, vx + sx); maxY = Math.max(maxY, vy + sy); maxZ = Math.max(maxZ, vz + sz);
        }
    }

    /** Normalises captured coordinates to be relative to {@code (minX,minY,minZ)}. */
    void finish() {
        if (!entries.isEmpty()) return;
        for (int i = 0; i < pendingStates.size(); i++) {
            int[] c = pendingCoords.get(i);
            entries.add(new Entry(pendingStates.get(i),
                    c[0] - minX, c[1] - minY, c[2] - minZ, c[3], c[4], c[5]));
        }
        pendingStates.clear();
        pendingCoords.clear();
        if (entries.isEmpty()) minX = minY = minZ = maxX = maxY = maxZ = 0;
        else { maxX -= minX; maxY -= minY; maxZ -= minZ; minX = minY = minZ = 0; }
    }

    public int size() { return entries.size(); }
    /** Voxel-space bounds relative to the paste origin (min corner is 0,0,0). */
    public Aabb bounds() { return new Aabb(minX, minY, minZ, maxX, maxY, maxZ); }
    public boolean isEmpty() { return entries.isEmpty(); }
    /** Inclusive minimum corner relative to the captured origin (always zero after finish). */
    public int minVx() { return minX; }
    public int minVy() { return minY; }
    public int minVz() { return minZ; }
    /** Exclusive maximum corner relative to the captured origin. */
    public int maxVx() { return maxX; }
    public int maxVy() { return maxY; }
    public int maxVz() { return maxZ; }
    public int widthVoxels() { return Math.max(0, maxX - minX); }
    public int heightVoxels() { return Math.max(0, maxY - minY); }
    public int depthVoxels() { return Math.max(0, maxZ - minZ); }
    public List<Entry> blocks() { return Collections.unmodifiableList(entries); }
}
