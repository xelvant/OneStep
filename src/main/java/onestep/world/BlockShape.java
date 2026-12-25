package onestep.world;

/** Built-in voxel-aligned block shapes. All boxes are exact 1/64-unit multiples. */
public enum BlockShape {
    CUBE, SLAB, STAIRS, SLOPE, CORNER, FENCE, PILLAR, CUSTOM;

    /** Builds unrotated boxes inside a block of {@code sx x sy x sz} voxels. */
    public VoxelBox[] boxes(int sx, int sy, int sz) {
        return switch (this) {
            case CUBE -> new VoxelBox[]{new VoxelBox(0, 0, 0, sx, sy, sz)};
            case SLAB -> new VoxelBox[]{new VoxelBox(0, 0, 0, sx, Math.max(1, sy / 2), sz)};
            case STAIRS -> stairs(sx, sy, sz, false);
            case SLOPE -> stairs(sx, sy, sz, true);
            case CORNER -> corner(sx, sy, sz);
            case FENCE -> fence(sx, sy, sz);
            case PILLAR -> new VoxelBox[]{new VoxelBox(Math.max(0, (sx - 16) / 2), 0,
                    Math.max(0, (sz - 16) / 2), Math.min(sx, 16), sy, Math.min(sz, 16))};
            case CUSTOM -> new VoxelBox[0];
        };
    }

    private static VoxelBox[] stairs(int sx, int sy, int sz, boolean smooth) {
        int steps = smooth ? 4 : 2;
        VoxelBox[] boxes = new VoxelBox[steps];
        for (int i = 0; i < steps; i++) {
            int x0 = i * sx / steps;
            int x1 = (i + 1) * sx / steps;
            int h = Math.max(1, sy * (i + 1) / steps);
            boxes[i] = new VoxelBox(x0, 0, 0, x1 - x0, h, sz);
        }
        return boxes;
    }

    private static VoxelBox[] corner(int sx, int sy, int sz) {
        int armX = Math.max(1, sx / 2), armZ = Math.max(1, sz / 2);
        return new VoxelBox[]{
                new VoxelBox(0, 0, 0, armX, sy, sz),
                new VoxelBox(0, 0, 0, sx, sy, armZ)
        };
    }

    private static VoxelBox[] fence(int sx, int sy, int sz) {
        int post = Math.max(1, Math.min(16, Math.min(sx, sz)));
        int ox = (sx - post) / 2, oz = (sz - post) / 2;
        int rail = Math.max(1, post / 3);
        return new VoxelBox[]{
                new VoxelBox(ox, 0, oz, post, sy, post),
                new VoxelBox(0, sy / 3, oz + rail, sx, rail, Math.max(1, post - 2 * rail)),
                new VoxelBox(0, 2 * sy / 3, oz + rail, sx, rail, Math.max(1, post - 2 * rail))
        };
    }
}
