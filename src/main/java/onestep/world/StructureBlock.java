package onestep.world;

import onestep.core.GameException;

/**
 * One block in a {@link Structure}, stored at its minimum voxel corner in structure-local
 * coordinates. The block footprint ({@code sx,sy,sz}) is explicit so a structure can be
 * rotated/mirrored without mutating the shared {@link BlockType} registry.
 *
 * <p>{@code faceRemap} packs six 3-bit slots (new face -> original face) using the face order
 * {@code 0=+X, 1=-X, 2=+Y, 3=-Y, 4=+Z, 5=-Z}. This records texture/geometry face changes
 * caused by structure transforms without touching textures or assets.
 */
public final class StructureBlock {
    public final BlockState state;
    public final int vx, vy, vz;
    public final int sx, sy, sz;
    public final int faceRemap;

    public StructureBlock(BlockState state, int vx, int vy, int vz) {
        this(state, vx, vy, vz, state == null ? Grid.VOXELS_PER_UNIT : Math.max(1, state.type().sizeX()),
                state == null ? Grid.VOXELS_PER_UNIT : Math.max(1, state.type().sizeY()),
                state == null ? Grid.VOXELS_PER_UNIT : Math.max(1, state.type().sizeZ()), identityFaceRemap());
    }

    public StructureBlock(BlockType type, int vx, int vy, int vz) {
        this(BlockState.of(type), vx, vy, vz);
    }

    public StructureBlock(BlockState state, int vx, int vy, int vz,
                          int sx, int sy, int sz, int faceRemap) {
        if (state == null) throw new GameException("StructureBlock state must not be null");
        if (sx <= 0 || sy <= 0 || sz <= 0) throw new GameException("StructureBlock footprint must be positive");
        this.state = state.copy();
        this.vx = vx; this.vy = vy; this.vz = vz;
        this.sx = sx; this.sy = sy; this.sz = sz;
        this.faceRemap = faceRemap & 0x3FFFF;
    }

    private StructureBlock(BlockState copiedState, int vx, int vy, int vz,
                           int sx, int sy, int sz, int faceRemap, boolean alreadyCopied) {
        this.state = alreadyCopied ? copiedState : copiedState.copy();
        this.vx = vx; this.vy = vy; this.vz = vz;
        this.sx = sx; this.sy = sy; this.sz = sz;
        this.faceRemap = faceRemap & 0x3FFFF;
    }

    public BlockType type() { return state.type(); }
    public int maxVx() { return vx + sx; }
    public int maxVy() { return vy + sy; }
    public int maxVz() { return vz + sz; }

    /** Original face index now drawn on the given face slot. */
    public int face(int slot) { return (faceRemap >>> (3 * Math.floorMod(slot, 6))) & 7; }

    public StructureBlock withFaceRemap(int remap) {
        return new StructureBlock(state, vx, vy, vz, sx, sy, sz, remap, true);
    }

    public StructureBlock withPosition(int nx, int ny, int nz) {
        return new StructureBlock(state, nx, ny, nz, sx, sy, sz, faceRemap, true);
    }

    /** Returns a fully independent copy (the {@link BlockState} is deep-copied). */
    public StructureBlock copy() {
        return new StructureBlock(state.copy(), vx, vy, vz, sx, sy, sz, faceRemap, true);
    }

    /**
     * Copies this block into a reusable target. Fields are final, so this returns the new
     * instance; the returned state is independent of this block.
     */
    public StructureBlock copyInto(StructureBlock target) {
        return target == null ? copy() : new StructureBlock(state, target.vx, target.vy, target.vz,
                target.sx, target.sy, target.sz, target.faceRemap, false);
    }

    /** Returns a transformed copy; used by {@link Structure#rotate(int)} and {@link Structure#mirror(int)}. */
    public StructureBlock transformed(int nx, int ny, int nz, int nsx, int nsy, int nsz,
                                      int newRotation, int newFaceRemap) {
        BlockState s = state.copy().rotation(newRotation);
        return new StructureBlock(s, nx, ny, nz, nsx, nsy, nsz, newFaceRemap, true);
    }

    public static int identityFaceRemap() {
        int r = 0;
        for (int i = 0; i < 6; i++) r |= i << (3 * i);
        return r;
    }

    /** newRemap[newFace] = oldRemap[newToOld[newFace]]. */
    public static int composeFaceRemap(int oldRemap, int[] newToOld) {
        int r = 0;
        for (int f = 0; f < 6; f++) {
            int source = newToOld[f];
            r |= ((oldRemap >>> (3 * source)) & 7) << (3 * f);
        }
        return r;
    }

    @Override public String toString() {
        return "StructureBlock(" + state.type().name + " @ " + vx + "," + vy + "," + vz
                + " size=" + sx + "x" + sy + "x" + sz + " rot=" + state.rotation() + ")";
    }
}
