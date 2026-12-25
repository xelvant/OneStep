package onestep.world;

/** An axis-aligned box in voxel units, relative to a block's minimum corner. */
public final class VoxelBox {
    public final int x, y, z, sx, sy, sz;

    public VoxelBox(int x, int y, int z, int sx, int sy, int sz) {
        if (sx <= 0 || sy <= 0 || sz <= 0) throw new IllegalArgumentException("voxel box size must be positive");
        this.x = x; this.y = y; this.z = z;
        this.sx = sx; this.sy = sy; this.sz = sz;
    }

    public int maxX() { return x + sx; }
    public int maxY() { return y + sy; }
    public int maxZ() { return z + sz; }

    /** Rotates around Y within a block of the given voxel footprint. */
    public VoxelBox rotated(int quarterTurns, int sizeX, int sizeZ) {
        int q = Math.floorMod(quarterTurns, 4);
        if (q == 0) return this;
        int rx = x, rz = z, rsx = sx, rsz = sz;
        for (int i = 0; i < q; i++) {
            int nx = sizeZ - (rz + rsz);
            int nz = rx;
            rx = nx; rz = nz;
            int t = rsx; rsx = rsz; rsz = t;
        }
        return new VoxelBox(rx, y, rz, rsx, sy, rsz);
    }

    @Override public String toString() {
        return "VoxelBox(" + x + "," + y + "," + z + " " + sx + "x" + sy + "x" + sz + ")";
    }
}
