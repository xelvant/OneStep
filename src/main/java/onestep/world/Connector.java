package onestep.world;

import onestep.core.GameException;
import onestep.math.Vec3;

/**
 * Immutable named attachment point on a {@link Structure}.
 *
 * <p>Rel coordinates and face indices use the library conventions: a {@link Vec3} component is
 * an integer voxel coordinate (1/64 world unit) and faces are
 * {@code 0=+X, 1=-X, 2=+Y, 3=-Y, 4=+Z, 5=-Z}. Rotation is a count of +90 degree quarter turns
 * about Y, matching {@link Vec3#rotateY(float)}: {@code (x,y,z) -> (z,y,-x)}.
 */
public final class Connector {
    public static final int FACE_PX = 0, FACE_NX = 1, FACE_PY = 2, FACE_NY = 3, FACE_PZ = 4, FACE_NZ = 5;

    /** old face -> new face for one +90 degree turn about Y. */
    private static final int[] Y_FACE = {FACE_NZ, FACE_PZ, FACE_PY, FACE_NY, FACE_PX, FACE_NX};
    private static final int[][] MIRROR_FACE = {
            {FACE_NX, FACE_PX, FACE_PY, FACE_NY, FACE_PZ, FACE_NZ}, // X
            {FACE_PX, FACE_NX, FACE_NY, FACE_PY, FACE_PZ, FACE_NZ}, // Y
            {FACE_PX, FACE_NX, FACE_PY, FACE_NY, FACE_NZ, FACE_PZ}  // Z
    };

    public final String name;
    public final Vec3 rel;
    public final int facing;

    public Connector(String name, Vec3 rel, int facing) {
        if (name == null || name.isBlank()) throw new GameException("Connector name must not be blank");
        if (rel == null) throw new GameException("Connector rel must not be null for " + name);
        this.name = name;
        this.rel = new Vec3(Math.round(rel.x), Math.round(rel.y), Math.round(rel.z));
        this.facing = Math.floorMod(facing, 6);
    }

    public String name() { return name; }

    /** Live vector; callers must not mutate it. Use {@link #relCopy()} to own a copy. */
    public Vec3 rel() { return rel; }

    public Vec3 relCopy() { return new Vec3(rel); }

    public int facing() { return facing; }

    public Connector copy() { return new Connector(name, rel, facing); }

    public Connector withPosition(Vec3 position) { return new Connector(name, position, facing); }

    public Connector withFacing(int newFacing) { return new Connector(name, rel, newFacing); }

    /** Returns a new connector rotated {@code r} quarter turns about Y. */
    public Connector rotated(int r) {
        int q = Math.floorMod(r, 4);
        Vec3 p = new Vec3(rel);
        int f = facing;
        for (int i = 0; i < q; i++) {
            rotatePointInto(p, p);
            f = Y_FACE[f];
        }
        return new Connector(name, p, f);
    }

    /** Returns a new connector mirrored about the plane through the local origin. */
    public Connector mirrored(int axis) {
        checkAxis(axis);
        Vec3 p = new Vec3(rel);
        mirrorPointInto(p, axis, p);
        return new Connector(name, p, MIRROR_FACE[axis][facing]);
    }

    public static void checkAxis(int axis) {
        if (axis < 0 || axis > 2) throw new GameException("Mirror axis must be 0=X, 1=Y or 2=Z, got " + axis);
    }

    /** Exact integer +90 degree Y rotation of a point on the voxel grid. */
    public static void rotatePointInto(Vec3 p, Vec3 out) {
        float x = p.x, z = p.z;
        out.set(z, p.y, -x);
    }

    /** Exact integer mirror of a point on the voxel grid. */
    public static void mirrorPointInto(Vec3 p, int axis, Vec3 out) {
        switch (axis) {
            case 0 -> out.set(-p.x, p.y, p.z);
            case 1 -> out.set(p.x, -p.y, p.z);
            case 2 -> out.set(p.x, p.y, -p.z);
            default -> throw new GameException("Mirror axis must be 0=X, 1=Y or 2=Z, got " + axis);
        }
    }

    /** Composes a face permutation with a Y rotation: returned map is newFace -> oldFace. */
    public static int[] yFaceInverse(int q) {
        int[] forward = {0, 1, 2, 3, 4, 5};
        for (int i = 0; i < Math.floorMod(q, 4); i++) {
            for (int f = 0; f < 6; f++) forward[f] = Y_FACE[forward[f]];
        }
        int[] inverse = new int[6];
        for (int oldFace = 0; oldFace < 6; oldFace++) inverse[forward[oldFace]] = oldFace;
        return inverse;
    }

    /** Face permutation for a mirror; returned map is newFace -> oldFace (self-inverse). */
    public static int[] mirrorFaceInverse(int axis) { return MIRROR_FACE[axis].clone(); }

    @Override public String toString() { return "Connector(" + name + " @ " + rel + ", facing=" + facing + ")"; }
}
