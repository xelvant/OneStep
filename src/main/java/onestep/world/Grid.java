package onestep.world;

import onestep.math.Vec3;
import onestep.math.Vec3i;

/** Exact voxel/unit conversions. One world unit is 64 voxels; one chunk edge is 1024 voxels. */
public final class Grid {
    private Grid() { }

    public static final int VOXELS_PER_UNIT = 64;
    public static final int CHUNK_UNITS = 16;
    public static final int CHUNK_VOXELS = VOXELS_PER_UNIT * CHUNK_UNITS;
    public static final float UNIT_PER_VOXEL = 1f / VOXELS_PER_UNIT;

    // Editor snapping is voxel-precise by default; callers can still widen it explicitly.
    private static volatile int snapVoxels = 1;

    public static int toVoxel(float unit) { return (int) Math.round(unit * VOXELS_PER_UNIT); }
    public static float toUnit(int voxel) { return voxel * UNIT_PER_VOXEL; }

    public static float snap(float v, float step) {
        if (step <= 0f) return v;
        return Math.round(v / step) * step;
    }

    public static Vec3 snapVec(Vec3 v, float step) {
        return new Vec3(snap(v.x, step), snap(v.y, step), snap(v.z, step));
    }

    public static float snapToBlock(float v) { return snap(v, 1f); }
    public static float snapToHalf(float v) { return snap(v, 0.5f); }
    public static float snapToVoxel(float v) { return toUnit(toVoxel(v)); }

    public static int cellOf(float unit) { return Math.floorDiv(toVoxel(unit), VOXELS_PER_UNIT); }
    public static int cellOfVoxel(int voxel) { return Math.floorDiv(voxel, VOXELS_PER_UNIT); }
    public static float cellCenter(int cell) { return (cell + 0.5f) * 1f; }

    public static int chunkOf(float unit) { return Math.floorDiv(toVoxel(unit), CHUNK_VOXELS); }
    public static int chunkOfVoxel(int voxel) { return Math.floorDiv(voxel, CHUNK_VOXELS); }
    public static int localInChunk(int voxel) { return Math.floorMod(voxel, CHUNK_VOXELS); }

    /** Six axis-aligned neighbour cells, written into {@code out}. */
    public static int neighbors6(Vec3i cell, Vec3i[] out) {
        int[][] d = {{1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0,0,1},{0,0,-1}};
        for (int i = 0; i < 6; i++) out[i].set(cell.x+d[i][0], cell.y+d[i][1], cell.z+d[i][2]);
        return 6;
    }

    /** 26 surrounding cells, written into {@code out}. */
    public static int neighbors26(Vec3i cell, Vec3i[] out) {
        int n = 0;
        for (int dx=-1; dx<=1; dx++) for (int dy=-1; dy<=1; dy++) for (int dz=-1; dz<=1; dz++) {
            if ((dx|dy|dz) == 0) continue;
            out[n++].set(cell.x+dx, cell.y+dy, cell.z+dz);
        }
        return n;
    }

    /** DDA traversal of unit cells along a ray; writes at most {@code out.length} cells. */
    public static int rayCells(Vec3 origin, Vec3 direction, float maxDist, Vec3i[] out) {
        int vx = toVoxel(origin.x), vy = toVoxel(origin.y), vz = toVoxel(origin.z);
        int stepX = direction.x > 0f ? 1 : -1;
        int stepY = direction.y > 0f ? 1 : -1;
        int stepZ = direction.z > 0f ? 1 : -1;
        float tDeltaX = Math.abs(direction.x) < 1e-8f ? Float.MAX_VALUE : VOXELS_PER_UNIT / Math.abs(direction.x);
        float tDeltaY = Math.abs(direction.y) < 1e-8f ? Float.MAX_VALUE : VOXELS_PER_UNIT / Math.abs(direction.y);
        float tDeltaZ = Math.abs(direction.z) < 1e-8f ? Float.MAX_VALUE : VOXELS_PER_UNIT / Math.abs(direction.z);
        float nextX = direction.x > 0f ? ((vx + 1) - origin.x * VOXELS_PER_UNIT) / direction.x
                : (direction.x < 0f ? (vx - origin.x * VOXELS_PER_UNIT) / direction.x : Float.MAX_VALUE);
        float nextY = direction.y > 0f ? ((vy + 1) - origin.y * VOXELS_PER_UNIT) / direction.y
                : (direction.y < 0f ? (vy - origin.y * VOXELS_PER_UNIT) / direction.y : Float.MAX_VALUE);
        float nextZ = direction.z > 0f ? ((vz + 1) - origin.z * VOXELS_PER_UNIT) / direction.z
                : (direction.z < 0f ? (vz - origin.z * VOXELS_PER_UNIT) / direction.z : Float.MAX_VALUE);
        int n = 0;
        float travelled = 0f;
        while (n < out.length && travelled <= maxDist) {
            out[n++].set(cellOfVoxel(vx), cellOfVoxel(vy), cellOfVoxel(vz));
            if (nextX <= nextY && nextX <= nextZ) {
                travelled = nextX; vx += stepX; nextX += tDeltaX;
            } else if (nextY <= nextZ) {
                travelled = nextY; vy += stepY; nextY += tDeltaY;
            } else {
                travelled = nextZ; vz += stepZ; nextZ += tDeltaZ;
            }
        }
        return n;
    }

    public static void setSnapSize(int voxels) {
        if (voxels < 1 || voxels > VOXELS_PER_UNIT) throw new IllegalArgumentException("snap voxels 1..64");
        snapVoxels = voxels;
    }

    public static int snapSize() { return snapVoxels; }
    public static float snapStep() { return snapVoxels * UNIT_PER_VOXEL; }
}
